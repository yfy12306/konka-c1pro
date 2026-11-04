package com.c1pro.key;

import android.app.PendingIntent;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.PackageInstaller;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * 应用管理：列举 / 安装 / 卸载 / 冻结 / 启动 / 停止。
 * 安装走 PackageInstaller Session：
 *   - 有 INSTALL_PACKAGES（平台签名）→ 完全静默
 *   - 没有 → 屏幕弹确认框，由辅助服务自动点"安装/继续"
 *   - 都不行 → 退回 exec `pm install`
 */
public final class Pkg {

    public static class PackageLite {
        public String pkg, version, path;
        public boolean system, enabled;
    }

    public static List<PackageLite> list(Context ctx) {
        List<PackageLite> out = new ArrayList<PackageLite>();
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> pis = pm.getInstalledPackages(PackageManager.MATCH_DISABLED_COMPONENTS);
        for (PackageInfo pi : pis) {
            PackageLite l = new PackageLite();
            l.pkg = pi.packageName;
            l.version = pi.versionName;
            ApplicationInfo ai = pi.applicationInfo;
            l.system = ai != null && (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            l.path = ai == null ? "" : ai.sourceDir;
            try {
                l.enabled = pm.getApplicationEnabledSetting(pi.packageName)
                        != PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER;
            } catch (Throwable t) {
                l.enabled = ai != null && ai.enabled;
            }
            out.add(l);
        }
        Collections.sort(out, new Comparator<PackageLite>() {
            public int compare(PackageLite a, PackageLite b) {
                return a.pkg.compareTo(b.pkg);
            }
        });
        return out;
    }

    /** 安装本地 APK 文件（agent 先 POST /file 推上来，再调 /install）。 */
    public static JSONObject installFile(Context ctx, File apk) {
        JSONObject o = new JSONObject();
        Recon.put(o, "apk", apk.getAbsolutePath());
        Recon.put(o, "size", apk.length());
        if (!apk.exists()) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "文件不存在");
            return o;
        }
        // 先做签名解析，把待装 APK 的信息告诉 agent（很有用：能看出厂商用什么密钥签的）
        try {
            PackageInfo pi = ctx.getPackageManager().getPackageArchiveInfo(
                    apk.getAbsolutePath(), PackageManager.GET_SIGNATURES);
            if (pi != null) {
                Recon.put(o, "targetPkg", pi.packageName);
                Recon.put(o, "targetVersion", pi.versionName);
                if (pi.signatures != null && pi.signatures.length > 0) {
                    Recon.put(o, "targetSigSha256", Recon.sha256(pi.signatures[0].toByteArray()));
                }
            }
        } catch (Throwable t) {
            Recon.put(o, "parseError", String.valueOf(t));
        }
        boolean silent = Recon.has(ctx, "android.permission.INSTALL_PACKAGES");
        Recon.put(o, "silentCapable", silent);
        PackageInstaller.Session s = null;
        OutputStream out = null;
        InputStream in = null;
        try {
            PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
            PackageInstaller.SessionParams p =
                    new PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL);
            p.setSize(apk.length());
            // 非静默安装更需要指定内部存储：从 U 盘（可移动存储）装到 /data 时，
            // 不设 installLocation 有可能被解析成"装到可移动存储"而失败。
            try {
                p.setInstallLocation(android.content.pm.PackageInfo.INSTALL_LOCATION_INTERNAL_ONLY);
            } catch (Throwable ignored) {
            }
            final int id = pi.createSession(p);
            s = pi.openSession(id);
            out = s.openWrite("c1prokey", 0, apk.length());
            in = new FileInputStream(apk);
            byte[] buf = new byte[65536];
            int n;
            long total = 0;
            while ((n = in.read(buf)) > 0) {
                out.write(buf, 0, n);
                total += n;
            }
            s.fsync(out);
            out.close();
            out = null;
            in.close();
            in = null;
            Intent cb = new Intent(ctx, InstallReceiver.class);
            cb.setAction("com.c1pro.key.INSTALL_RESULT");
            cb.putExtra("sessionId", id);
            cb.putExtra("apk", apk.getAbsolutePath());
            PendingIntent pending = PendingIntent.getBroadcast(ctx, id, cb,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            InstallReceiver.expect(id, apk.getAbsolutePath());
            s.commit(pending.getIntentSender());
            // commit 只是"提交"，真实结果异步回到 InstallReceiver。
            // 这里绝不能报 ok=true，否则 agent 会以为已经装好了。
            Recon.put(o, "committed", true);
            Recon.put(o, "ok", false);
            Recon.put(o, "pending", true);
            Recon.put(o, "sessionId", id);
            Recon.put(o, "bytesWritten", total);
            Recon.put(o, "note", (silent ? "静默安装（INSTALL_PACKAGES 已授予）"
                    : "会弹确认框，需辅助服务自动点击或人工确认")
                    + "；真实结果请轮询 GET /installresults 直到出现该 sessionId 的 SUCCESS/FAILURE");
            Report.log("安装会话已提交 id=" + id + " " + apk.getName() + " (" + total + "B)，等待回调");
        } catch (Throwable t) {
            Recon.put(o, "committed", false);
            Recon.put(o, "ok", false);
            Recon.put(o, "error", String.valueOf(t));
            // 退路：exec pm install。注意它以 app uid 运行，没有 INSTALL_PACKAGES 时必然失败，
            // 只是顺手一试，不要指望它。
            Shell.Res r = Shell.sh("pm install -r -d '" + apk.getAbsolutePath() + "' 2>&1", 120000);
            Recon.put(o, "execFallback", r.brief());
            Recon.put(o, "execFallbackOk", r.ran && r.exit == 0
                    && (r.out + r.err).contains("Success"));
            Report.log("[!] PackageInstaller 失败: " + t + " ; exec pm install: " + r.brief());
        } finally {
            // Session 必须 close，否则反复安装会累积废弃 session
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
        return o;
    }

    public static JSONObject uninstall(Context ctx, String pkg) {
        JSONObject o = new JSONObject();
        Recon.put(o, "pkg", pkg);
        // 硬保护：把自己卸了 = 屏幕/U盘/HTTP 三个出口同时消失，且无法远程恢复
        if (pkg == null || pkg.equals(ctx.getPackageName())) {
            Recon.put(o, "ok", false);
            Recon.put(o, "refused", true);
            Recon.put(o, "error", "REFUSED: 不允许卸载 C1Pro Key 自身。"
                    + "要收尾请改用 POST /shutdown（停服务）或在系统设置里手动卸载");
            Report.log("[安全] 拒绝卸载自身");
            return o;
        }
        // 有 DELETE_PACKAGES → PackageInstaller.uninstall 静默
        try {
            PackageInstaller pi = ctx.getPackageManager().getPackageInstaller();
            Intent cb = new Intent(ctx, InstallReceiver.class);
            cb.setAction("com.c1pro.key.UNINSTALL_RESULT");
            cb.putExtra("pkg", pkg);
            PendingIntent pending = PendingIntent.getBroadcast(ctx, pkg.hashCode(), cb,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            pi.uninstall(pkg, pending.getIntentSender());
            Recon.put(o, "ok", true);
            Recon.put(o, "via", "PackageInstaller.uninstall");
            Recon.put(o, "silentCapable", Recon.has(ctx, "android.permission.DELETE_PACKAGES"));
            return o;
        } catch (Throwable t) {
            Recon.put(o, "apiError", String.valueOf(t));
        }
        Shell.Res r = Shell.sh("pm uninstall --user 0 '" + pkg + "' 2>&1");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "via", "exec pm uninstall --user 0");
        Recon.put(o, "exec", r.brief());
        return o;
    }

    public static String launch(Context ctx, String pkg) {
        try {
            Intent i = ctx.getPackageManager().getLaunchIntentForPackage(pkg);
            if (i == null) {
                // 没有 launcher 入口的包，尝试 MAIN 活动
                i = new Intent(Intent.ACTION_MAIN);
                i.setPackage(pkg);
            }
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "launched " + pkg;
        } catch (Throwable t) {
            // 平台签名可用 START_ANY_ACTIVITY 强启任意 Activity
            Shell.Res r = Shell.sh("monkey -p '" + pkg + "' -c android.intent.category.LAUNCHER 1 2>&1");
            return "launch FAIL(" + t + ") -> monkey: " + r.brief();
        }
    }

    public static String stop(Context ctx, String pkg) {
        try {
            if (Recon.has(ctx, "android.permission.FORCE_STOP_PACKAGES")) {
                // 隐藏 API：ActivityManager.forceStopPackage
                Object am = ctx.getSystemService(Context.ACTIVITY_SERVICE);
                java.lang.reflect.Method m = am.getClass().getMethod("forceStopPackage", String.class);
                m.invoke(am, pkg);
                return "forceStopPackage OK " + pkg;
            }
        } catch (Throwable t) {
            Report.log("[!] forceStopPackage: " + t);
        }
        try {
            android.app.ActivityManager am = (android.app.ActivityManager)
                    ctx.getSystemService(Context.ACTIVITY_SERVICE);
            am.killBackgroundProcesses(pkg);
        } catch (Throwable ignored) {
        }
        Shell.Res r = Shell.sh("am force-stop '" + pkg + "' 2>&1");
        return "am force-stop: " + r.brief();
    }

    /** 把 APK 字节写到可写目录，返回文件。 */
    public static File stash(Context ctx, byte[] data, String name) {
        File dir = ctx.getExternalFilesDir(null);
        if (dir == null) dir = new File(ctx.getFilesDir(), "incoming");
        if (!dir.exists() && !dir.mkdirs()) {
            Report.log("[!] stash 目录创建失败: " + dir);
            dir = ctx.getFilesDir();
        }
        File f = new File(dir, name);
        OutputStream out = null;
        try {
            out = new java.io.FileOutputStream(f);
            out.write(data);
            out.flush();
            return f;
        } catch (Throwable t) {
            Report.log("[!] stash 写入失败: " + t);
            if (f.exists()) f.delete();     // 别留下半个文件被后续 install 当成完整包
            return null;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }
}

package com.c1pro.key;

import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.TreeSet;

/**
 * Stage 2：打开 ADB 的全部尝试。
 *
 * 设计要点：
 *  - 每条尝试独立 try/catch，一条失败不影响其它条；
 *  - 成功判据只有一个：读 /proc/net/tcp 看目标端口是否进入 LISTEN（不看返回值）；
 *  - 全部尝试的结果写进 Report.data["adbAttempts"]，屏幕与 U 盘报告都能看到；
 *  - 极端情况（一条都不成）下，本类会把"为什么不成"逐条写清楚，供 agent 决策下一步。
 */
public final class AdbOpener {

    /**
     * 候选 ADB 端口：5555 是标准，但**厂商改端口很常见**，必须逐个探：
     * 3268 = HY300 系 RK 固件；3333 = Wanbo T6 Max（cleanyourtv 实测：mDNS `_adb._tcp` 广播 3333，
     * 而 5555 直接拒连）；5556 偶见。
     * 不放 5037（那是 host 侧 adb server 的端口，设备不会听），也不放 6666/7777/8888/9999
     * —— 那些端口上常有别的服务，会造成"ADB 已开"的误判并给出错误的 connect 提示。
     */
    public static final int[] CANDIDATE_PORTS = {5555, 3268, 3333, 5556};

    /** 防止服务周期重试与 HTTP /adb/enable 同时跑（会互相踩 setprop 与 adb_enabled）。 */
    private static final Object LOCK = new Object();
    private static volatile boolean running = false;

    public static void runAll(Context ctx) {
        runAll(ctx, false);
    }

    /**
     * @param aggressive true 时才跑 A7（盲写厂商 persist.* 属性）。
     *                   A7 不记录原值就可能翻掉不可逆的工厂标志位
     *                   （cleanyourtv 记录过 Haier/CVTE 打开隐藏工厂项后 Input 键与 HDMI-CEC 永久失效），
     *                   所以默认不在无人值守的自动流程里跑。
     */
    public static void runAll(Context ctx, boolean aggressive) {
        synchronized (LOCK) {
            if (running) {
                Report.log("[i] 开 ADB 流程已在进行中，跳过本次重复触发");
                return;
            }
            running = true;
        }
        try {
            runAllInner(ctx, aggressive);
        } finally {
            running = false;
        }
    }

    private static void runAllInner(Context ctx, boolean aggressive) {
        Report.log("========== Stage 2 打开 ADB：开始 ==========");
        JSONArray attempts = new JSONArray();
        Recon.put(Report.data, "adbAttempts", attempts);

        TreeSet<Integer> before = Recon.currentListenPorts();
        Report.log("尝试前 LISTEN 端口: " + before);

        // 已经在听就不用折腾了
        int already = firstAdbPort(before);
        if (already > 0) {
            Report.log("★★★ ADB 端口 " + already + " 已在监听，跳过所有尝试");
            record(attempts, "R0-already-listening", true, "port " + already + " already LISTEN");
            finish(ctx, attempts, already);
            return;
        }

        attempt(ctx, attempts, "A1-settings-global-adb-enabled", new Body() {
            public String run(Context c) { return a1(c); }
        });
        attempt(ctx, attempts, "A2-setprop-reflection", new Body() {
            public String run(Context c) { return a2(c); }
        });
        attempt(ctx, attempts, "A3-setprop-exec", new Body() {
            public String run(Context c) { return a3(c); }
        });
        attempt(ctx, attempts, "A4-settings-cmd-exec", new Body() {
            public String run(Context c) { return a4(c); }
        });
        attempt(ctx, attempts, "A5-su", new Body() {
            public String run(Context c) { return a5(c); }
        });
        attempt(ctx, attempts, "A6-dumpsys-adb-service-call", new Body() {
            public String run(Context c) { return a6(c); }
        });
        if (aggressive) {
            attempt(ctx, attempts, "A7-vendor-prop-scan(AGGRESSIVE)", new Body() {
                public String run(Context c) { return a7(c); }
            });
        } else {
            record(attempts, "A7-vendor-prop-scan", false,
                    "SKIP: 非 aggressive 模式。A7 会盲写固件里所有名字像厂商开关的 persist.* 属性，"
                            + "不记录原值就可能翻掉不可逆的工厂标志位。要跑请 POST /adb/enable?aggressive=1");
            Report.log("[i] A7 已跳过（非 aggressive 模式）");
        }

        TreeSet<Integer> after = Recon.currentListenPorts();
        int port = firstAdbPort(after);
        Report.log("尝试后 LISTEN 端口: " + after);
        finish(ctx, attempts, port);
    }

    private interface Body { String run(Context c); }

    private static void attempt(Context ctx, JSONArray arr, String name, Body b) {
        Report.log("--- 尝试 " + name + " ---");
        String detail;
        boolean ok = false;
        try {
            detail = b.run(ctx);
        } catch (Throwable t) {
            detail = "EXCEPTION " + t.getClass().getSimpleName() + ": " + t.getMessage();
            Report.log("[!] " + name + " 异常: " + t);
        }
        // 唯一可信判据：端口
        int p = firstAdbPort(Recon.currentListenPorts());
        ok = p > 0;
        record(arr, name, ok, detail + (ok ? ("  => LISTEN on " + p) : ""));
        Report.log("    结果: " + (ok ? ("成功，端口 " + p) : "未成功") + " | " + Shell.trunc(detail, 500));
    }

    private static void record(JSONArray arr, String name, boolean ok, String detail) {
        JSONObject o = new JSONObject();
        try {
            o.put("name", name);
            o.put("ok", ok);
            o.put("detail", detail);
            o.put("ts", System.currentTimeMillis());
            arr.put(o);
        } catch (Throwable ignored) {
        }
    }

    private static void finish(Context ctx, JSONArray attempts, int port) {
        JSONObject o = Report.section("adbResult");
        // 端口在听还不够，必须通过 ADB 协议握手才算真的开了
        int verified = verifiedAdbPort();
        try {
            o.put("success", verified > 0);
            o.put("port", verified);
            o.put("portListening", port);
            o.put("handshakeVerified", verified > 0);
            o.put("attempts", attempts);
            o.put("listenNow", new JSONArray(new ArrayList<Integer>(Recon.currentListenPorts())));
            o.put("adbEnabledSetting",
                    Settings.Global.getInt(ctx.getContentResolver(), "adb_enabled", -1));
            o.put("initSvcAdbd", Shell.getprop("init.svc.adbd"));
            o.put("roAdbSecure", Shell.getprop("ro.adb.secure"));
            if (verified > 0) {
                String ip = Net.primaryIp(ctx);
                o.put("connectHint", "adb connect " + ip + ":" + verified);
                Report.log("★★★★★ ADB 已开启并通过握手确证：adb connect " + ip + ":" + verified
                        + (Shell.getprop("ro.adb.secure").equals("0")
                            ? "  (ro.adb.secure=0，无需授权弹窗)" : "  (首次连接需在屏幕上允许 USB 调试)")
                        + " ★★★★★");
            } else if (port > 0) {
                o.put("connectHint", "");
                Report.log("[!] 端口 " + port + " 在监听但 ADB 握手失败 —— 那不是 adbd，别当成成功");
            } else {
                o.put("connectHint", "");
                Report.log("[X] 所有自动尝试均未打开 ADB 端口。请看 adbAttempts 里每条的失败原因，"
                        + "下一步走：工程 Activity 自动点击（需先开辅助服务）/ 自制 OTA / 拆机。");
            }
        } catch (Throwable t) {
            Report.log("finish error: " + t);
        }
    }

    public static int firstAdbPort(TreeSet<Integer> ports) {
        for (int p : CANDIDATE_PORTS) if (ports.contains(p)) return p;
        return -1;
    }

    /**
     * ADB 协议握手：发一个 A_CNXN 包，看对端是否回 A_CNXN 或 A_AUTH。
     * 这是"这个端口上真的是 adbd"的唯一确证 —— 光看端口在听不够
     * （5555 上也可能是别的服务，会给出错误的 connect 提示）。
     */
    public static boolean isAdbd(int port) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 800);
            s.setSoTimeout(3000);
            byte[] payload = "host::features=cmd,shell_v2".getBytes("UTF-8");
            int A_CNXN = 0x4e584e43;
            int crc = 0;
            for (byte b : payload) crc += (b & 0xFF);
            byte[] msg = new byte[24 + payload.length];
            putLE(msg, 0, A_CNXN);
            putLE(msg, 4, 0x01000000);          // version
            putLE(msg, 8, 256 * 1024);          // maxdata
            putLE(msg, 12, payload.length);
            putLE(msg, 16, crc);
            putLE(msg, 20, A_CNXN ^ 0xFFFFFFFF);
            System.arraycopy(payload, 0, msg, 24, payload.length);
            s.getOutputStream().write(msg);
            s.getOutputStream().flush();
            byte[] hdr = new byte[24];
            int off = 0;
            while (off < 24) {
                int n = s.getInputStream().read(hdr, off, 24 - off);
                if (n < 0) break;
                off += n;
            }
            if (off < 4) return false;
            int cmd = getLE(hdr, 0);
            int A_AUTH = 0x48545541;
            boolean ok = (cmd == A_CNXN) || (cmd == A_AUTH);
            Report.log("ADB 握手 127.0.0.1:" + port + " -> "
                    + (ok ? ("是 adbd（回包 0x" + Integer.toHexString(cmd) + "）") : "不是 adbd"));
            return ok;
        } catch (Throwable t) {
            Report.log("[!] ADB 握手 :" + port + " 失败: " + t);
            return false;
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static void putLE(byte[] b, int off, int v) {
        b[off] = (byte) (v & 0xFF);
        b[off + 1] = (byte) ((v >> 8) & 0xFF);
        b[off + 2] = (byte) ((v >> 16) & 0xFF);
        b[off + 3] = (byte) ((v >> 24) & 0xFF);
    }

    private static int getLE(byte[] b, int off) {
        return (b[off] & 0xFF) | ((b[off + 1] & 0xFF) << 8)
                | ((b[off + 2] & 0xFF) << 16) | ((b[off + 3] & 0xFF) << 24);
    }

    /** 返回第一个通过 ADB 握手确证的端口，-1 表示没有。 */
    public static int verifiedAdbPort() {
        for (int p : CANDIDATE_PORTS) {
            if (Recon.portOpen(p) && isAdbd(p)) return p;
        }
        return -1;
    }

    // ---------------------------------------------------------------- A1
    /** WRITE_SECURE_SETTINGS → Settings.Global.adb_enabled = 1（只起 USB adbd，是 A2 的前置）。 */
    private static String a1(Context c) {
        if (!Recon.has(c, "android.permission.WRITE_SECURE_SETTINGS")) {
            return "SKIP: 无 WRITE_SECURE_SETTINGS（说明本 APK 不是平台密钥签名，或平台证书不匹配）";
        }
        int before = readAdbEnabled(c);
        boolean w1 = putGlobalInt(c, "adb_enabled", 1);
        int after = readAdbEnabled(c);
        // 有些固件还需要 development_settings_enabled
        putGlobalInt(c, "development_settings_enabled", 1);
        return "WRITE_SECURE_SETTINGS granted; adb_enabled " + before + " -> " + after
                + " (putInt=" + w1 + ")";
    }

    // ---------------------------------------------------------------- A2
    /** 反射 SystemProperties.set 打开 TCP 端口，再重启 adbd。 */
    private static String a2(Context c) {
        StringBuilder sb = new StringBuilder();
        boolean p1 = Shell.setprop("service.adb.tcp.port", "5555");
        boolean p2 = Shell.setprop("persist.adb.tcp.port", "5555");
        boolean p3 = Shell.setprop("persist.sys.adb.tcp.port", "5555");
        sb.append("setprop service=").append(p1).append(" persist=").append(p2)
                .append(" persist.sys=").append(p3).append("; ");
        // 重启 adbd 让它读到新端口
        Shell.setprop("ctl.restart", "adbd");
        sleep(600);
        // 再拨一次开关
        if (Recon.has(c, "android.permission.WRITE_SECURE_SETTINGS")) {
            putGlobalInt(c, "adb_enabled", 0);
            sleep(400);
            putGlobalInt(c, "adb_enabled", 1);
            sleep(1200);
        }
        sb.append("after: service.adb.tcp.port='").append(Shell.getprop("service.adb.tcp.port"))
                .append("' init.svc.adbd=").append(Shell.getprop("init.svc.adbd"))
                .append(" ports=").append(Recon.currentListenPorts());
        return sb.toString();
    }

    // ---------------------------------------------------------------- A3
    /** exec setprop（绕过反射限制）。 */
    private static String a3(Context c) {
        Shell.Res r = Shell.sh("setprop service.adb.tcp.port 5555; "
                + "setprop persist.adb.tcp.port 5555; "
                + "setprop persist.sys.adb.tcp.port 5555; "
                + "setprop ctl.restart adbd; "
                + "getprop service.adb.tcp.port; getprop init.svc.adbd");
        sleep(1200);
        return "sh: " + r.brief() + " | ports=" + Recon.currentListenPorts();
    }

    // ---------------------------------------------------------------- A4
    /** exec settings 命令（settings 以 shell uid 运行，自带 WRITE_SECURE_SETTINGS）。 */
    private static String a4(Context c) {
        Shell.Res r = Shell.sh("settings put global adb_enabled 1; "
                + "settings put global development_settings_enabled 1; "
                + "settings get global adb_enabled");
        sleep(800);
        Shell.Res r2 = Shell.sh("setprop service.adb.tcp.port 5555; stop adbd; start adbd");
        sleep(1200);
        return "settings: " + r.brief() + " || adbd restart: " + r2.brief()
                + " | ports=" + Recon.currentListenPorts();
    }

    // ---------------------------------------------------------------- A5
    /** 若存在 su：一步到位（永久无线 ADB + root）。 */
    private static String a5(Context c) {
        if (!Report.section("binaries").optBoolean("hasSu", false)) {
            return "SKIP: 未发现 su";
        }
        String script = "setprop persist.adb.tcp.port 5555;"
                + "setprop service.adb.tcp.port 5555;"
                + "setprop persist.service.adb.enable 1;"
                + "settings put global adb_enabled 1;"
                + "stop adbd; start adbd;"
                + "id; getprop ro.debuggable; getprop service.adb.tcp.port";
        Shell.Res r = Shell.su(script);
        if (!r.ran || r.exit != 0) {
            Shell.Res r2 = Shell.suStdin(script);
            return "su -c: " + r.brief() + " || su stdin: " + r2.brief();
        }
        sleep(1500);
        return "su OK: " + r.brief() + " | ports=" + Recon.currentListenPorts();
    }

    // ---------------------------------------------------------------- A6
    /** 查 adb 相关服务是否存在（只读，不做盲调事务码）。 */
    private static String a6(Context c) {
        StringBuilder sb = new StringBuilder();
        Shell.Res r1 = Shell.sh("cmd adb 2>&1 | head -20");
        sb.append("cmd adb: ").append(Shell.trunc(r1.out + r1.err, 200)).append(" || ");
        Shell.Res r2 = Shell.sh("service list 2>/dev/null | grep -i adb");
        sb.append("service list: ").append(Shell.trunc(r2.out + r2.err, 200));
        // 不再盲调 `service call adb 1..3`：IAdbManager 的事务码在不同 Android 版本上
        // 对应不同方法，盲调可能触发非预期行为（而且几乎肯定被 SELinux 拒）。
        sb.append(" | ports=").append(Recon.currentListenPorts());
        return sb.toString();
    }

    // ---------------------------------------------------------------- A7
    /**
     * 扫描固件里所有"看起来像厂商 ADB 开关"的属性名，逐个置 1 试试。
     * 廉价 ODM 固件常留 persist.sys.factory.adb / persist.vendor.adb.tcp.port 之类的触发器。
     */
    private static String a7(Context c) {
        List<String> keys = new ArrayList<String>();
        java.util.Map<String, String> all = Shell.getpropAll();
        for (String k : all.keySet()) {
            String low = k.toLowerCase();
            if ((low.contains("adb") || low.contains("debug") || low.contains("engineer")
                    || low.contains("factory")) && k.startsWith("persist")) {
                keys.add(k);
            }
        }
        // 常见候选（即使当前不存在也试，setprop 可能创建）
        String[] guess = {"persist.sys.adb.enable", "persist.sys.factory.adb",
                "persist.vendor.adb.tcp.port", "persist.service.adb.enable",
                "persist.sys.usb.config", "persist.adb.tcp.port",
                "persist.sys.engineer.adb", "persist.factory.adb"};
        for (String g : guess) if (!keys.contains(g)) keys.add(g);
        StringBuilder sb = new StringBuilder();
        JSONObject originals = new JSONObject();
        for (String k : keys) {
            // 先把原值记下来：盲写厂商属性可能翻掉不可逆的工厂标志位，
            // 没有原值就没法回滚，也没法事后判断是哪个属性起了作用。
            Recon.put(originals, k, Shell.getprop(k));
            if (k.equals("persist.sys.usb.config")) {
                Shell.setprop(k, "mtp,adb");
                sb.append(k).append("=mtp,adb; ");
            } else if (k.toLowerCase().contains("port")) {
                Shell.setprop(k, "5555");
                sb.append(k).append("=5555; ");
            } else {
                Shell.setprop(k, "1");
                sb.append(k).append("=1; ");
            }
        }
        Recon.put(Report.section("adbResult"), "a7OriginalProps", originals);
        Shell.setprop("ctl.restart", "adbd");
        sleep(1200);
        sb.append("tried=").append(keys.size())
                .append(" originals=").append(originals)
                .append(" ports=").append(Recon.currentListenPorts());
        return sb.toString();
    }

    /** 回滚 A7 写过的属性（agent 可远程调用）。 */
    public static String restoreA7Props() {
        JSONObject originals = Report.section("adbResult").optJSONObject("a7OriginalProps");
        if (originals == null) return "没有 A7 的原值记录（说明没跑过 aggressive 模式）";
        StringBuilder sb = new StringBuilder();
        java.util.Iterator<String> it = originals.keys();
        while (it.hasNext()) {
            String k = it.next();
            String v = originals.optString(k, "");
            Shell.setprop(k, v);
            sb.append(k).append('=').append(v).append("; ");
        }
        Report.log("A7 属性已回滚: " + sb);
        return sb.toString();
    }

    // ---------------------------------------------------------------- helpers

    public static int readAdbEnabled(Context c) {
        try {
            return Settings.Global.getInt(c.getContentResolver(), "adb_enabled", -1);
        } catch (Throwable t) {
            return -2;
        }
    }

    public static boolean putGlobalInt(Context c, String key, int val) {
        try {
            return Settings.Global.putInt(c.getContentResolver(), key, val);
        } catch (Throwable t) {
            Report.log("[!] Settings.Global.putInt(" + key + ") 失败: " + t);
            return false;
        }
    }

    public static boolean putSecureInt(Context c, String key, int val) {
        try {
            return Settings.Secure.putInt(c.getContentResolver(), key, val);
        } catch (Throwable t) {
            Report.log("[!] Settings.Secure.putInt(" + key + ") 失败: " + t);
            return false;
        }
    }

    public static boolean putSecureString(Context c, String key, String val) {
        try {
            return Settings.Secure.putString(c.getContentResolver(), key, val);
        } catch (Throwable t) {
            Report.log("[!] Settings.Secure.putString(" + key + ") 失败: " + t);
            return false;
        }
    }

    public static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** 供 HTTP /adb/enable 调用：跑完后再刷一次侦察里的端口与 adb 状态。 */
    public static JSONObject runAndReport(Context ctx, boolean aggressive) {
        runAll(ctx, aggressive);
        JSONObject o = Report.section("adbResult");
        Recon.put(o, "listenNow",
                new JSONArray(new ArrayList<Integer>(Recon.currentListenPorts())));
        return o;
    }

    /** 列出所有可能的工程 Activity（供 agent 决定点哪个）。 */
    public static JSONArray engineerTargets(Context ctx) {
        return Report.section("components").optJSONArray("engineerActivities");
    }

    /** 尝试启动一个 Activity（agent 远程调用；配合辅助服务自动拨开关）。 */
    public static String startActivity(Context ctx, String pkg, String cls) {
        try {
            Intent i = new Intent();
            i.setClassName(pkg, cls);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "started " + pkg + "/" + cls;
        } catch (Throwable t) {
            return "FAIL " + pkg + "/" + cls + ": " + t;
        }
    }

    /** 跳转被隐藏的开发者选项页（ADBHelper 已验证的路线）。 */
    public static String openDevSettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "opened ACTION_APPLICATION_DEVELOPMENT_SETTINGS";
        } catch (Throwable t) {
            return "FAIL dev settings: " + t;
        }
    }

    public static String openAccessibilitySettings(Context ctx) {
        try {
            Intent i = new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "opened ACTION_ACCESSIBILITY_SETTINGS";
        } catch (Throwable t) {
            return "FAIL accessibility settings: " + t;
        }
    }

    public static boolean pmHas(Context c, String perm) {
        return c.checkCallingOrSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
    }
}

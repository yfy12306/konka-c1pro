package com.c1pro.key;

import android.content.ComponentName;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.PowerManager;
import android.provider.Settings;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStreamReader;
import java.util.ArrayList;
import java.util.List;

/**
 * 系统级操作集合。每个方法都返回字符串结果（成功/失败原因），供 agent 直接读取，
 * 绝不抛异常到调用方——极端情况下（权限全无）也要把"为什么不行"讲清楚。
 */
public final class Ops {

    public static final String A11Y_COMPONENT = "com.c1pro.key/.KeyAccessibility";

    // ------------------------------------------------------------- 辅助服务

    /**
     * 用 WRITE_SECURE_SETTINGS 直接把自己的辅助服务打开（无需用户去设置里点）。
     * 这是"人只负责安装"的关键一步：有了辅助服务，后续所有弹窗都能自动确认。
     */
    public static String enableAccessibility(Context ctx) {
        if (!Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS")) {
            return "SKIP: 无 WRITE_SECURE_SETTINGS，需要用户手动到 设置→无障碍 里开启 C1Pro Key"
                    + "（可调用 /open/a11y 让投影仪跳到该页面）";
        }
        try {
            String cur = Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_accessibility_services");
            if (cur == null) cur = "";
            String mine = A11Y_COMPONENT;
            String next;
            if (cur.contains(mine)) {
                next = cur;
            } else if (cur.trim().isEmpty()) {
                next = mine;
            } else {
                next = cur + ":" + mine;
            }
            boolean a = Settings.Secure.putString(ctx.getContentResolver(),
                    "enabled_accessibility_services", next);
            boolean b = Settings.Secure.putInt(ctx.getContentResolver(), "accessibility_enabled", 1);
            // dispatchGesture 不需要 touch_exploration（那是"探索模式"，开了反而会让
            // 遥控器/触摸行为变得怪异），这里显式关掉，避免别的工具把它打开。
            Settings.Secure.putInt(ctx.getContentResolver(), "touch_exploration_enabled", 0);
            String r = "enabled_accessibility_services=" + next + " (put=" + a
                    + ") accessibility_enabled=1 (put=" + b + ")";
            Report.log("辅助服务已写入: " + r);
            return r;
        } catch (Throwable t) {
            Report.log("[!] enableAccessibility 失败: " + t);
            return "FAIL: " + t;
        }
    }

    public static boolean accessibilityRunning() {
        return KeyAccessibility.instance != null;
    }

    public static String a11yStatus(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("serviceInstanceAlive", accessibilityRunning());
            o.put("enabledList", Settings.Secure.getString(ctx.getContentResolver(),
                    "enabled_accessibility_services"));
            o.put("accessibilityEnabled",
                    Settings.Secure.getInt(ctx.getContentResolver(), "accessibility_enabled", -1));
        } catch (Throwable t) {
            Recon.put(o, "error", String.valueOf(t));
        }
        return o.toString();
    }

    // --------------------------------------------------------------- 设置项

    /** 一次性把"适合被 agent 长期控制"的系统设置都调好（全部可逆，逐项报告）。 */
    public static String tuneForAgent(Context ctx) {
        List<String> log = new ArrayList<String>();
        if (Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS")) {
            log.add("screensaver_enabled=0 -> "
                    + AdbOpener.putSecureInt(ctx, "screensaver_enabled", 0));
            log.add("screensaver_activate_on_sleep=0 -> "
                    + AdbOpener.putSecureInt(ctx, "screensaver_activate_on_sleep", 0));
            log.add("screensaver_activate_on_dock=0 -> "
                    + AdbOpener.putSecureInt(ctx, "screensaver_activate_on_dock", 0));
            log.add("stay_on_while_plugged_in=7 -> "
                    + AdbOpener.putGlobalInt(ctx, "stay_on_while_plugged_in", 7));
            log.add("development_settings_enabled=1 -> "
                    + AdbOpener.putGlobalInt(ctx, "development_settings_enabled", 1));
            log.add("install_non_market_apps=1 -> "
                    + AdbOpener.putSecureInt(ctx, "install_non_market_apps", 1));
            log.add("screen_off_timeout=2147483647 -> "
                    + putSystemInt(ctx, "screen_off_timeout", 2147483647));
            log.add("accelerometer_rotation=0 -> "
                    + putSystemInt(ctx, "accelerometer_rotation", 0));
            // 全局去广告 DNS：Android 9 起内置 Private DNS(DoT)，不需要装任何 App、不需要 root。
            // 这台机器上尤其重要 —— GKD 全线只出 arm64-v8a/x86_64，32 位 RK3326 装不上，
            // 所以"跳过开屏广告"类方案不可用，只能在 DNS 层拦。
            log.add("private_dns=AdGuard -> " + setPrivateDns(ctx, DEFAULT_AD_DNS));
        } else {
            log.add("SKIP: 无 WRITE_SECURE_SETTINGS，无法调整系统设置");
        }
        // 忽略电池优化（普通 API，需要用户确认弹窗；有辅助服务时可自动点）
        try {
            android.os.PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null) {
                log.add("ignoringBatteryOptimizations=" + pm.isIgnoringBatteryOptimizations(
                        ctx.getPackageName()));
            }
        } catch (Throwable t) {
            log.add("battery: " + t);
        }
        String r = String.join("\n", log);
        Report.log("tuneForAgent:\n" + r);
        return r;
    }

    /** 默认去广告 DoT 主机名（AdGuard Public DNS）。 */
    public static final String DEFAULT_AD_DNS = "dns.adguard-dns.com";

    /**
     * 把 TVBox/FongMi 的配置地址送进播放器。
     *
     * <p>为什么需要这个：投影仪只有遥控器，逐字敲 {@code http://127.0.0.1:8787/tvbox.json}
     * 极其痛苦，而且敲错一个字符就加载失败。三条路一起给：
     * <ol>
     *   <li>写进系统剪贴板 → 在输入框长按/按菜单选「粘贴」</li>
     *   <li>辅助服务 {@code ACTION_SET_TEXT} 直接填进当前焦点输入框（最省事，需先点进配置输入框）</li>
     *   <li>把配置 JSON 本体写到 U 盘 → 播放器若支持本地文件导入就能直接选</li>
     * </ol>
     * 另外提供极短别名 {@code /t}，真要手敲也只有 17 个字符。
     */
    public static JSONObject pushPlayerConfig(Context ctx, boolean typeIt) {
        JSONObject o = new JSONObject();
        String url = TvBox.configUrl();
        String shortUrl = "http://127.0.0.1:" + App.httpPort + "/t";
        Recon.put(o, "configUrl", url);
        Recon.put(o, "shortUrl", shortUrl);
        Recon.put(o, "configVersion", TvBox.CONFIG_VERSION);

        // 1) 剪贴板
        boolean clip = false;
        try {
            android.content.ClipboardManager cm = (android.content.ClipboardManager)
                    ctx.getSystemService(Context.CLIPBOARD_SERVICE);
            if (cm != null) {
                cm.setPrimaryClip(android.content.ClipData.newPlainText("c1pro-tvbox", url));
                clip = true;
            }
        } catch (Throwable t) {
            Recon.put(o, "clipboardError", String.valueOf(t));
        }
        Recon.put(o, "clipboardSet", clip);

        // 2) 辅助服务直接填进焦点输入框
        boolean typed = false;
        if (typeIt) {
            if (KeyAccessibility.instance != null) {
                typed = KeyAccessibility.instance.inputText(url);
                Recon.put(o, "typedIntoFocusedField", typed);
                if (!typed) {
                    Recon.put(o, "typeHint", "ACTION_SET_TEXT 失败：确认光标已经在配置输入框里"
                            + "（先在播放器里点进「配置地址」输入框，再调本接口）");
                }
            } else {
                Recon.put(o, "typedIntoFocusedField", false);
                Recon.put(o, "typeHint", "辅助服务未连接。先 POST /a11y/enable（需 WRITE_SECURE_SETTINGS），"
                        + "或在系统设置→无障碍里手动开启 C1Pro Key");
            }
        }

        // 3) 配置本体写到所有可写目录（含 U 盘），供支持本地导入的播放器直接选
        org.json.JSONArray files = new org.json.JSONArray();
        try {
            String body = TvBox.multiConfig(ctx);
            for (File d : ReportWriter.writableDirs(ctx)) {
                File f = new File(d, "tvbox.json");
                if (ReportWriter.writeText(f, body)) files.put(f.getAbsolutePath());
            }
            String cms = TvBox.cmsConfig(ctx);
            for (File d : ReportWriter.writableDirs(ctx)) {
                File f = new File(d, "tvbox-cms.json");
                if (ReportWriter.writeText(f, cms)) files.put(f.getAbsolutePath());
            }
        } catch (Throwable t) {
            Recon.put(o, "fileError", String.valueOf(t));
        }
        Recon.put(o, "writtenFiles", files);

        Recon.put(o, "steps", "① 打开 FongMi（图标名「影视」）→ 设置 → 配置地址\n"
                + "② 三选一：\n"
                + "   a) 光标在输入框里时调 POST /fongmi/push?type=1 —— 辅助服务直接把地址填进去（最省事）\n"
                + "   b) 在输入框长按/按菜单选「粘贴」—— 地址已在剪贴板\n"
                + "   c) 手敲短地址 " + shortUrl + "（17 个字符）\n"
                + "③ 确定 → 首页应出现「暴風/非凡/量子」等源\n"
                + "④ 若播放器支持本地文件导入，也可直接选 U 盘里的 tvbox.json（路径见 writtenFiles）");
        Report.log("推送播放器配置: " + url + " 剪贴板=" + clip + " 已填入=" + typed
                + " 落盘=" + files.length() + " 个");
        return o;
    }

    /**
     * 默认桌面（HOME）管理。
     *
     * <p>换桌面这一步最容易翻车，所以把三件事一次做完并如实报告：
     * ① 列出所有 HOME 候选（含优先级）② 试 {@code cmd package set-home-activity}
     * ③ 拉起系统桌面选择器让人工兜底。
     *
     * <p>注意 {@code cmd package set-home-activity} 需要 shell uid，本 APK 以 app uid 跑
     * **大概率会被拒** —— 那就如实报告失败并给出人工路径，不假装成功。
     * 上游 cleanyourtv 在两台 Android 9 投影仪上都记录过：该命令**打印 Success 但 HOME 仍指原厂桌面**，
     * 所以成功后还要回读确认。
     */
    public static JSONObject homeManage(Context ctx, String wantPkg) {
        JSONObject o = new JSONObject();
        // ① 当前 HOME 是谁
        String current = "";
        try {
            android.content.Intent q = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            q.addCategory(android.content.Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri = ctx.getPackageManager().resolveActivity(q, 0);
            if (ri != null && ri.activityInfo != null) {
                current = ri.activityInfo.packageName + "/" + ri.activityInfo.name;
            }
        } catch (Throwable t) {
            Recon.put(o, "resolveError", String.valueOf(t));
        }
        Recon.put(o, "currentHome", current);

        // ② 所有 HOME 候选（用 exec 拿优先级，app uid 也能跑 query-activities）
        Shell.Res q = Shell.sh("cmd package query-activities --brief -a android.intent.action.MAIN "
                + "-c android.intent.category.HOME 2>&1", 20000);
        Recon.put(o, "candidates", q.ran ? q.out.trim() : ("exec 不可用: " + q.brief()));

        String target = (wantPkg == null || wantPkg.trim().isEmpty())
                ? "com.gathin.tvhome" : wantPkg.trim();
        Recon.put(o, "target", target);

        // ③ 试 set-home-activity（Android 9 只接受组件名，不接受裸包名）
        Shell.Res s = Shell.sh("cmd package set-home-activity --user 0 " + target
                + "/.MainActivity 2>&1", 20000);
        Recon.put(o, "setHomeExec", s.brief());
        Recon.put(o, "setHomeLikelyOk", s.ran && s.exit == 0
                && (s.out + s.err).toLowerCase().contains("success"));

        // ④ 回读确认 —— 打印 Success 不等于生效（上游两份投影仪记录都踩过）
        String after = "";
        try {
            android.content.Intent q2 = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            q2.addCategory(android.content.Intent.CATEGORY_HOME);
            android.content.pm.ResolveInfo ri2 = ctx.getPackageManager().resolveActivity(q2, 0);
            if (ri2 != null && ri2.activityInfo != null) {
                after = ri2.activityInfo.packageName + "/" + ri2.activityInfo.name;
            }
        } catch (Throwable ignored) {
        }
        Recon.put(o, "homeAfter", after);
        boolean took = after.startsWith(target);
        Recon.put(o, "ok", took);

        if (took) {
            Recon.put(o, "note", "★ HOME 已切到 " + target + "。按遥控器 Home 键验证；"
                    + "若厂商固件有守卫（可能 force-stop 新桌面），重启后再确认一次");
        } else {
            Recon.put(o, "note", "set-home-activity 未生效（当前 HOME 仍是 " + after + "）。"
                    + "国产固件常见，三条出路：\n"
                    + "  ① 人工：POST /open?what=home 拉起系统桌面选择器，用遥控器选 " + target + "\n"
                    + "  ② 可逆：保持原厂桌面 enabled，用 launcher 自带的 HomeKeyService（无障碍服务）"
                    + "做窗口重定向 —— 需把它的 stock_home_redirect 改成 '" + current.split("/")[0]
                    + "' 后重编 launcher（Wanbo T6 Max 实测有效）\n"
                    + "  ③ 激进：POST /disable?pkg=" + current.split("/")[0] + " 禁用原厂桌面"
                    + "（Redmi Projector Lite 实测有效，但**有黑屏风险，必须先确认 ADB 或本接口还能用**）");
        }
        Report.log("homeManage: current=" + current + " target=" + target
                + " after=" + after + " ok=" + took);
        return o;
    }

    /**
     * 设置 / 关闭 Android 9+ 的 Private DNS（DoT）。传 null 或空 = 恢复自动。
     *
     * <p>这是本机最有效的全局去广告手段：不需要装 App、不需要 root、不需要改 hosts。
     * 需要 WRITE_SECURE_SETTINGS（平台签名可拿到），否则退化成 exec settings。
     */
    public static String setPrivateDns(Context ctx, String host) {
        boolean clear = (host == null || host.trim().isEmpty());
        String mode = clear ? "opportunistic" : "hostname";
        String spec = clear ? "" : host.trim();
        StringBuilder sb = new StringBuilder();
        boolean ok = false;
        if (Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS")) {
            boolean a = putGlobalString(ctx, "private_dns_mode", mode);
            boolean b = putGlobalString(ctx, "private_dns_specifier", spec);
            ok = a && b;
            sb.append("API: private_dns_mode=").append(mode).append('(').append(a)
                    .append(") private_dns_specifier=").append(spec.isEmpty() ? "(空)" : spec)
                    .append('(').append(b).append(')');
        } else {
            sb.append("无 WRITE_SECURE_SETTINGS，改走 exec settings");
        }
        if (!ok) {
            Shell.Res r = Shell.sh("settings put global private_dns_mode " + mode
                    + " && settings put global private_dns_specifier "
                    + (spec.isEmpty() ? "''" : spec) + " 2>&1");
            sb.append(" | exec: ").append(r.brief());
            ok = r.ran && r.exit == 0;
        }
        // 读回确认（写成功不等于生效，DoT 主机名不可达时系统会退回）
        String nowMode = Settings.Global.getString(ctx.getContentResolver(), "private_dns_mode");
        String nowSpec = Settings.Global.getString(ctx.getContentResolver(), "private_dns_specifier");
        sb.append(" | 读回: mode=").append(nowMode).append(" specifier=").append(nowSpec);
        sb.append(ok ? " | OK" : " | 可能未生效");
        if (!clear && ok) {
            sb.append("\n注意：DoT 主机名不可达时系统会短暂断网再回退。")
                    .append("若发现网络异常，POST /dns?host=off 恢复。")
                    .append("\n可选主机名：dns.adguard-dns.com（含成人内容过滤用 dns-family.adguard-dns.com）、")
                    .append("dns.alidns.com（国内快，广告过滤弱）、doh.pub（腾讯，国内快）");
        }
        Report.log("setPrivateDns(" + (clear ? "off" : spec) + "): " + sb);
        return sb.toString();
    }

    private static boolean putGlobalString(Context c, String key, String val) {
        try {
            return Settings.Global.putString(c.getContentResolver(), key, val);
        } catch (Throwable t) {
            Report.log("[!] Settings.Global.putString(" + key + ") 失败: " + t);
            return false;
        }
    }

    /**
     * 切到 HDMI 输入。
     *
     * <p>Android 上 HDMI 输入走 TvInputFramework：
     * {@code content://android.media.tv/passthrough/<TvInputService组件>/<硬件ID>}。
     * 各厂商组件名不同（XGIMI=com.xgimi.tvinput/.inputservice.Hdmi1TvInputService/HW1，
     * Amlogic=com.droidlogic.tvinput/.services.Hdmi1InputService/HW5，RK 多为厂商自研），
     * 所以先用 Recon 探测到的真实组件名，探不到就把候选逐个试一遍并如实报告。
     *
     * <p>另一种可能是 YIUI 的 HDMI 是**硬件直通**（遥控器按"信源"直接切面板，不经过 Android），
     * 那样这里所有尝试都会失败 —— 报告里会明确说明，让人改用遥控器。
     */
    public static JSONObject openHdmi(Context ctx, String wantId) {
        JSONObject o = new JSONObject();
        org.json.JSONArray tried = new org.json.JSONArray();
        java.util.List<String> ids = Report.section("hdmi").optJSONArray("inputIds") != null
                ? jsonArrayToList(Report.section("hdmi").optJSONArray("inputIds"))
                : new ArrayList<String>();
        if (ids.isEmpty()) {
            ids.add("HW1");
            ids.add("HW5");
            ids.add("HDMI1");
            ids.add("1");
        }
        if (wantId != null && !wantId.trim().isEmpty()) {
            ids.add(0, wantId.trim());
        }
        String svc = Report.section("hdmi").optString("tvInputService", "");
        java.util.List<String> svcs = new ArrayList<String>();
        if (!svc.isEmpty()) svcs.add(svc);
        // 常见厂商组件名兜底
        svcs.add("com.rockchip.tvinput/.services.Hdmi1InputService");
        svcs.add("com.droidlogic.tvinput/.services.Hdmi1InputService");
        svcs.add("com.xgimi.tvinput/.inputservice.Hdmi1TvInputService");
        svcs.add("com.mediatek.tvinput/.services.HDMIInputService");

        boolean any = false;
        String lastErr = "";
        for (String s : svcs) {
            for (String id : ids) {
                String uri = "content://android.media.tv/passthrough/"
                        + android.net.Uri.encode(s) + "/" + id;
                String res = startPassthrough(ctx, uri);
                JSONObject t = new JSONObject();
                Recon.put(t, "service", s);
                Recon.put(t, "hwId", id);
                Recon.put(t, "uri", uri);
                Recon.put(t, "result", res);
                tried.put(t);
                if (res.startsWith("OK")) {
                    any = true;
                    Recon.put(o, "ok", true);
                    Recon.put(o, "used", uri);
                    Recon.put(o, "tried", tried);
                    Report.log("★ HDMI 输入已切换: " + uri);
                    return o;
                }
                lastErr = res;
                if (res.contains("SecurityException") || res.contains("permission")) break;
            }
            if (any) break;
        }
        Recon.put(o, "ok", false);
        Recon.put(o, "tried", tried);
        Recon.put(o, "lastError", lastErr);
        Recon.put(o, "hint", "全部候选失败。两种可能：①本机 HDMI 是硬件直通（不经过 Android），"
                + "请用遥控器按「信源/输入」键切换；②TvInputService 组件名不在候选里 —— "
                + "GET /stage 看 hdmi 板块里探测到的真实组件名，再用 ?id= 或 POST /activity 指定。");
        Report.log("[!] HDMI 切换失败，试了 " + tried.length() + " 个组合，最后错误: " + lastErr);
        return o;
    }

    private static String startPassthrough(Context ctx, String uri) {
        try {
            android.content.Intent i = new android.content.Intent(android.content.Intent.ACTION_VIEW);
            i.setData(android.net.Uri.parse(uri));
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "OK startActivity";
        } catch (Throwable t1) {
            // 退路：用 am start（shell uid 有时能拉起普通应用拉不起的 TvInput）
            Shell.Res r = Shell.sh("am start -a android.intent.action.VIEW -d '" + uri
                    + "' -f 0x10000000 2>&1");
            String s = r.brief();
            if (r.ran && r.exit == 0 && !s.contains("Error")) return "OK am start";
            return "FAIL api=" + t1 + " ; am=" + s;
        }
    }

    private static java.util.List<String> jsonArrayToList(org.json.JSONArray a) {
        java.util.List<String> l = new ArrayList<String>();
        if (a != null) for (int i = 0; i < a.length(); i++) l.add(a.optString(i));
        return l;
    }

    public static boolean putSystemInt(Context c, String key, int val) {        try {
            return Settings.System.putInt(c.getContentResolver(), key, val);
        } catch (Throwable t) {
            Report.log("[!] Settings.System.putInt(" + key + ") 失败: " + t);
            return false;
        }
    }

    // ----------------------------------------------------------- 组件开关

    /** 冻结/解冻系统应用（等价 pm disable-user / enable）。 */
    public static String setComponentState(Context ctx, String pkg, int state) {
        // 硬保护：agent 一个误传就可能把自己冻结/卸载，此后屏幕、U盘、HTTP 三个出口全没
        if (pkg == null || pkg.equals(ctx.getPackageName())) {
            return "REFUSED: 不允许对 C1Pro Key 自身（" + ctx.getPackageName()
                    + "）执行冻结/解冻 —— 那会同时切断屏幕、U盘、HTTP 三个出口";
        }
        try {
            ctx.getPackageManager().setApplicationEnabledSetting(pkg, state, 0);
            int now = ctx.getPackageManager().getApplicationEnabledSetting(pkg);
            return "OK setApplicationEnabledSetting(" + pkg + "," + state + ") now=" + now;
        } catch (Throwable t) {
            String viaExec = execPm(ctx, state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER
                    ? ("disable-user --user 0 " + pkg) : ("enable " + pkg));
            return "API FAIL(" + t + ") -> exec pm: " + viaExec;
        }
    }

    public static String execPm(Context ctx, String args) {
        Shell.Res r = Shell.sh("pm " + args + " 2>&1");
        return "exit=" + r.exit + " " + Shell.trunc(r.out + r.err, 400);
    }

    public static String execCmd(Context ctx, String line) {
        return execCmd(ctx, line, false);
    }

    /**
     * 执行 shell。
     *
     * @param withSu 显式要求用 su 再跑一遍。**默认不自动用 su** —— 否则 agent 发一条
     *               `exec?cmd=reboot` 会被以 root 重复执行一次，且无法只跑非 root 版本。
     */
    public static String execCmd(Context ctx, String line, boolean withSu) {
        Shell.Res r = Shell.sh(line);
        JSONObject o = new JSONObject();
        Recon.put(o, "cmd", line);
        Recon.put(o, "ran", r.ran);
        Recon.put(o, "exit", r.exit);
        Recon.put(o, "timedOut", r.timedOut);
        Recon.put(o, "out", cap(r.out, 512 * 1024));
        Recon.put(o, "err", cap(r.err, 64 * 1024));
        if (withSu && Report.section("binaries").optBoolean("hasSu", false)) {
            Shell.Res rs = Shell.su(line);
            Recon.put(o, "suExit", rs.exit);
            Recon.put(o, "suOut", cap(rs.out, 512 * 1024));
            Recon.put(o, "suErr", cap(rs.err, 64 * 1024));
        } else if (Report.section("binaries").optBoolean("hasSu", false)) {
            Recon.put(o, "suHint", "本机有 su；要用 root 跑同一条命令请加 &su=1");
        }
        return o.toString();
    }

    private static String cap(String s, int n) {
        if (s == null) return "";
        return s.length() <= n ? s : s.substring(0, n) + "\n…[截断，原长 " + s.length() + "]";
    }

    // --------------------------------------------------------------- 日志

    /** logcat：有 READ_LOGS 就能读全量，否则只能读自己的。 */
    public static String logcat(Context ctx, int lines, String filter) {
        int n = Math.max(10, Math.min(20000, lines));   // 夹紧：?n=0 或负数会让循环立即结束并误报
        StringBuilder sb = new StringBuilder();
        Process p = null;
        try {
            List<String> cmd = new ArrayList<String>();
            cmd.add("/system/bin/logcat");
            cmd.add("-d");
            cmd.add("-t");
            cmd.add(String.valueOf(n));
            if (filter != null && !filter.trim().isEmpty()) {
                cmd.add(filter.trim());
            }
            p = new ProcessBuilder(cmd).redirectErrorStream(true).start();
            BufferedReader br = new BufferedReader(new InputStreamReader(p.getInputStream(), "UTF-8"));
            String l;
            int count = 0;
            int cap = 4 * 1024 * 1024;
            while ((l = br.readLine()) != null && count < n && sb.length() < cap) {
                sb.append(l).append('\n');
                count++;
            }
            try { br.close(); } catch (Throwable ignored) {}
            if (!p.waitFor(20, java.util.concurrent.TimeUnit.SECONDS)) {
                p.destroyForcibly();
                sb.append("[logcat 超时被杀]\n");
            }
        } catch (Throwable t) {
            sb.append("[logcat error: ").append(t).append("]\n");
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
        if (sb.length() == 0) {
            sb.append("[logcat 无输出：可能被 SELinux 拦，或需要 READ_LOGS 权限（当前=")
                    .append(Recon.has(ctx, "android.permission.READ_LOGS")).append("）]\n");
        }
        return sb.toString();
    }

    /** dumpsys：有 DUMP 权限可走 API，否则试 exec。输出封顶 4MB，防 OOM。 */
    public static String dumpsys(Context ctx, String what) {
        String w = (what == null || what.trim().isEmpty()) ? "" : what.trim();
        Shell.Res r = Shell.sh("dumpsys " + w + " 2>&1 | head -c 4194304", 60000);
        if (r.ran && r.out.length() > 20) return cap(r.out, 4 * 1024 * 1024);
        return "[dumpsys 不可用: " + r.brief() + " ; DUMP 权限="
                + Recon.has(ctx, "android.permission.DUMP") + "]";
    }

    // --------------------------------------------------------------- 重启

    public static String reboot(Context ctx, String target) {
        String t = target == null ? "" : target.trim();
        // 优先 API（需要 REBOOT 权限，平台签名可得）
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm != null && Recon.has(ctx, "android.permission.REBOOT")) {
                if (t.isEmpty()) pm.reboot(null);
                else pm.reboot(t);
                return "PowerManager.reboot('" + t + "') 已调用";
            }
        } catch (Throwable e) {
            Report.log("[!] PowerManager.reboot 失败: " + e);
        }
        Shell.Res r = t.isEmpty() ? Shell.sh("reboot") : Shell.sh("reboot " + t);
        if (r.ran && r.exit == 0) return "exec reboot " + t + " OK";
        if (Report.section("binaries").optBoolean("hasSu", false)) {
            Shell.Res rs = Shell.su("reboot " + t);
            if (rs.ran && rs.exit == 0) return "su reboot " + t + " OK";
        }
        return "FAIL: api=" + r.brief() + " ; REBOOT 权限="
                + Recon.has(ctx, "android.permission.REBOOT");
    }

    // --------------------------------------------------------------- 唤醒

    public static PowerManager.WakeLock holdWakeLock(Context ctx, long ms) {
        try {
            PowerManager pm = (PowerManager) ctx.getSystemService(Context.POWER_SERVICE);
            if (pm == null) return null;
            PowerManager.WakeLock wl = pm.newWakeLock(
                    PowerManager.PARTIAL_WAKE_LOCK, "c1prokey:run");
            wl.setReferenceCounted(false);
            wl.acquire(ms);
            return wl;
        } catch (Throwable t) {
            Report.log("[!] wakelock: " + t);
            return null;
        }
    }

    // --------------------------------------------------------------- 汇总

    /** 当前能力快照：agent 一进来先读这个，就知道能干什么。 */
    public static JSONObject capabilities(Context ctx) {
        JSONObject o = new JSONObject();
        boolean sig = Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS");
        boolean inject = Recon.has(ctx, "android.permission.INJECT_EVENTS");
        boolean instPkg = Recon.has(ctx, "android.permission.INSTALL_PACKAGES");
        boolean delPkg = Recon.has(ctx, "android.permission.DELETE_PACKAGES");
        boolean compState = Recon.has(ctx, "android.permission.CHANGE_COMPONENT_ENABLED_STATE");
        boolean fb = Recon.has(ctx, "android.permission.READ_FRAME_BUFFER");
        boolean logs = Recon.has(ctx, "android.permission.READ_LOGS");
        boolean dump = Recon.has(ctx, "android.permission.DUMP");
        boolean rebootP = Recon.has(ctx, "android.permission.REBOOT");
        boolean su = Report.section("binaries").optBoolean("hasSu", false);
        boolean a11y = accessibilityRunning();
        boolean adbOk = Report.section("adbResult").optBoolean("success", false);
        int adbPort = Report.section("adbResult").optInt("port", -1);
        boolean exec = Report.section("selinux").optBoolean("execWorks", false);

        Recon.put(o, "level", level(sig, inject, su, adbOk, a11y));
        // 侦察没跑完时各 section 是空的，agent 不能把 false 当成"真的没有"
        Recon.put(o, "reconDone", Recon.isDone());
        Recon.put(o, "WRITE_SECURE_SETTINGS", sig);
        Recon.put(o, "INJECT_EVENTS", inject);
        Recon.put(o, "INSTALL_PACKAGES", instPkg);
        Recon.put(o, "DELETE_PACKAGES", delPkg);
        Recon.put(o, "CHANGE_COMPONENT_ENABLED_STATE", compState);
        Recon.put(o, "READ_FRAME_BUFFER", fb);
        Recon.put(o, "READ_LOGS", logs);
        Recon.put(o, "DUMP", dump);
        Recon.put(o, "REBOOT", rebootP);
        Recon.put(o, "hasSu", su);
        Recon.put(o, "accessibilityRunning", a11y);
        Recon.put(o, "adbListening", adbOk);
        Recon.put(o, "adbPort", adbPort);
        Recon.put(o, "execSystemBin", exec);
        // 逐项能力
        Recon.put(o, "canScreenshot", fb || a11y || Media.projectionReady() || exec);
        // 诚实区分"能注入手势"和"能注入按键"：
        // AccessibilityService 只能 dispatchGesture（坐标手势）+ 少量 globalAction，
        // **不能注入任意 D-pad 按键**。C1 Pro 没有触摸屏、YIUI 是 D-pad 界面，
        // 所以只有 a11y 时坐标点击对 TV 式 UI 往往无效 —— 这一点必须如实告诉 agent，
        // 否则它会以为自己能控制设备而反复失败。
        Recon.put(o, "canInjectTouch", inject || a11y || exec);
        Recon.put(o, "canInjectKeys", inject || exec || su
                || (a11y && false));   // a11y 只能 HOME/BACK/RECENTS/音量，不算通用按键注入
        Recon.put(o, "canInjectKeysViaA11yGlobalAction", a11y);
        Recon.put(o, "canInjectInput", inject || exec || su);
        Recon.put(o, "inputCaveat", (inject || exec || su) ? ""
                : "只有无障碍服务：能注入手势与 HOME/BACK/RECENTS/音量，"
                + "但不能注入任意 D-pad 按键；本机无触摸屏，坐标点击对 D-pad 界面可能无效。"
                + "真正的兜底是拿到 INJECT_EVENTS（平台签名）或 shell。");
        Recon.put(o, "canInstallSilently", instPkg || (a11y && exec));
        Recon.put(o, "canFreezeSystemApps", compState || exec || su);
        Recon.put(o, "canEnableAdb", sig || su || exec);
        Recon.put(o, "canReboot", rebootP || su || exec);
        Recon.put(o, "canReadFullLogcat", logs || su);
        Recon.put(o, "canDumpsys", dump || su || exec);
        Recon.put(o, "canFlashOta",
                Report.section("certs").optBoolean("otaIsAospTestkey", false) && (rebootP || su));
        Recon.put(o, "canBackupPartitions", su);
        return o;
    }

    private static String level(boolean sig, boolean inject, boolean su, boolean adbOk, boolean a11y) {
        if (su) return "L3-root";
        if (adbOk) return "L2-adb";
        if (sig && inject) return "L1-platform-full";
        if (sig) return "L1-platform";
        if (a11y) return "L0-accessibility";
        return "L0-basic";
    }

    /** 把能力快照写进报告。 */
    public static void refreshCapabilities(Context ctx) {
        try {
            Report.putRoot("capabilities", capabilities(ctx));
        } catch (Throwable ignored) {
        }
    }

    /** 供屏幕显示：一行摘要。 */
    public static String capabilityLine(Context ctx) {
        JSONObject c = capabilities(ctx);
        return "能力等级=" + c.optString("level")
                + " 截屏=" + yn(c.optBoolean("canScreenshot"))
                + " 注入=" + yn(c.optBoolean("canInjectInput"))
                + " 静默装=" + yn(c.optBoolean("canInstallSilently"))
                + " 冻结预装=" + yn(c.optBoolean("canFreezeSystemApps"))
                + " 开ADB=" + yn(c.optBoolean("canEnableAdb"))
                + " 刷OTA=" + yn(c.optBoolean("canFlashOta"))
                + " 备份分区=" + yn(c.optBoolean("canBackupPartitions"));
    }

    private static String yn(boolean b) {
        return b ? "可" : "否";
    }

    /** 列出所有已安装包的精简 JSON（agent 用）。 */
    public static JSONArray packageArray(Context ctx) {
        JSONArray a = new JSONArray();
        try {
            for (Pkg.PackageLite p : Pkg.list(ctx)) {
                JSONObject o = new JSONObject();
                o.put("pkg", p.pkg);
                o.put("version", p.version);
                o.put("system", p.system);
                o.put("enabled", p.enabled);
                o.put("path", p.path);
                a.put(o);
            }
        } catch (Throwable t) {
            Report.log("[!] packageArray: " + t);
        }
        return a;
    }

    /** 供 ComponentName 使用的常量，避免 import 未用告警。 */
    public static ComponentName self(Context ctx) {
        return new ComponentName(ctx, MainActivity.class);
    }
}

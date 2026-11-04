package com.c1pro.key;

import android.content.Context;
import android.os.Environment;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.util.ArrayList;
import java.util.List;

/**
 * 报告落盘 —— **U 盘出口**，是"人作为信息中转"的主通道。
 *
 * 关键点：{@code getExternalFilesDirs(null)} 会返回**所有已挂载卷**（含 U 盘 OTG）上的
 * app 私有目录，写这些目录**不需要任何存储权限**。U 盘插回电脑后，报告就在
 * {@code <U盘>/Android/data/com.c1pro.key/files/} 下。
 *
 * 另外还会尝试写 U 盘根目录 / 内部存储根目录（需要 WRITE_EXTERNAL_STORAGE，成功与否都记录）。
 * 服务里每 30 秒重写一次，所以 U 盘什么时候插进来都能拿到最新报告。
 */
public final class ReportWriter {

    public static final String DIR_NAME = "C1ProKey";

    /** 所有可写目录：app 私有外部目录（含 U 盘）+ 各卷根目录下的 C1ProKey。 */
    public static List<File> writableDirs(Context ctx) {
        List<File> out = new ArrayList<File>();
        try {
            File[] fs = ctx.getExternalFilesDirs(null);
            if (fs != null) for (File f : fs) {
                if (f == null) continue;
                if (f.exists() || f.mkdirs()) out.add(f);
            }
        } catch (Throwable t) {
            Report.log("[!] getExternalFilesDirs: " + t);
        }
        // 各卷根目录（U 盘根 / 内部存储根），便于人直接用文件管理器看到
        try {
            File storage = new File("/storage");
            String[] vols = storage.list();
            if (vols != null) for (String v : vols) {
                File d = new File(storage, v + "/" + DIR_NAME);
                if (d.exists() || d.mkdirs()) {
                    if (d.canWrite()) out.add(d);
                }
            }
        } catch (Throwable ignored) {
        }
        try {
            File ext = Environment.getExternalStorageDirectory();
            if (ext != null) {
                File d = new File(ext, DIR_NAME);
                if (d.exists() || d.mkdirs()) if (d.canWrite()) out.add(d);
            }
        } catch (Throwable ignored) {
        }
        // 内部私有目录兜底（一定可写）
        out.add(ctx.getFilesDir());
        return out;
    }

    /** 上次写盘内容的指纹；内容没变就不重写，避免每 30 秒磨 U 盘闪存。 */
    private static String lastFingerprint = "";
    private static final List<String> lastPaths = new ArrayList<String>();

    /** 日志单独一个指纹：日志一直在长，不能让它带着其它 5 个文件一起每分钟重写。 */
    private static String lastLogFingerprint = "";
    private static String lastSummary = "";
    private static long lastSummaryAt = 0;

    /** 写全部报告文件，返回成功写入的路径列表。内容未变化时跳过实际写盘。 */
    public static synchronized List<String> writeAll(Context ctx) {
        List<File> dirs = writableDirs(ctx);

        String json = Report.json();
        String verdict = humanSummary(ctx);
        String pkgs = packageText(ctx);
        String props = propsText();
        String readme = agentReadme(ctx);
        String log = Report.logText();

        // 主指纹**不含日志**：日志每时每刻都在长，含进去会让去重 100% 失效，
        // 变成每分钟把 6 个文件 × N 个目录全量重写（磨 U 盘闪存）。
        String fp = digest(json, verdict, pkgs, props, readme);
        StringBuilder dirSig = new StringBuilder();
        for (File d : dirs) dirSig.append(d.getAbsolutePath()).append(';');
        fp = fp + "#" + digest(dirSig.toString());
        String logFp = digest(log);

        boolean mainChanged = !fp.equals(lastFingerprint) || lastPaths.isEmpty();
        boolean logChanged = !logFp.equals(lastLogFingerprint);
        if (!mainChanged && !logChanged) {
            Report.logQuiet("报告内容未变化，跳过写盘（" + lastPaths.size() + " 个文件已是最新）");
            return lastPaths;
        }
        List<String> ok = new ArrayList<String>();
        for (File d : dirs) {
            if (mainChanged) {
                ok.addAll(write(d, "report.json", json));
                ok.addAll(write(d, "00-先看这个-判定结果.txt", verdict));
                ok.addAll(write(d, "packages.txt", pkgs));
                ok.addAll(write(d, "props.txt", props));
                ok.addAll(write(d, "AGENT-README.txt", readme));
            }
            if (logChanged) ok.addAll(write(d, "report-log.txt", log));
        }
        if (mainChanged) {
            lastFingerprint = fp;
            lastPaths.clear();
            lastPaths.addAll(ok);
        }
        if (logChanged) lastLogFingerprint = logFp;
        Report.logQuiet("报告已写入 " + ok.size() + " 个文件，目录数=" + dirs.size()
                + (mainChanged ? "" : "（仅日志）"));
        try {
            JSONObject o = Report.section("reportFiles");
            o.put("count", lastPaths.size());
            o.put("dirs", dirs.size());
            org.json.JSONArray a = new org.json.JSONArray();
            for (String s : lastPaths) a.put(s);
            o.put("paths", a);
        } catch (Throwable ignored) {
        }
        return ok.isEmpty() ? lastPaths : ok;
    }

    /** 分段喂 MessageDigest，避免把几 MB 的报告拼成一个巨型 String 再 getBytes()。 */
    private static String digest(String... parts) {
        try {
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-256");
            for (String s : parts) {
                if (s == null) continue;
                md.update(s.getBytes("UTF-8"));   // 显式 UTF-8，不用平台默认字符集
                md.update((byte) 0x1F);           // 分隔符，避免拼接歧义
            }
            byte[] d = md.digest();
            StringBuilder sb = new StringBuilder();
            for (byte b : d) sb.append(String.format("%02x", b));
            return sb.toString();
        } catch (Throwable t) {
            return "digest-error-" + System.nanoTime();   // 失败就当作"变了"，宁可多写一次
        }
    }

    /** 强制重写（忽略指纹），供 /report/save 与「写回 U 盘」按钮使用。 */
    public static synchronized List<String> forceWriteAll(Context ctx) {
        lastFingerprint = "";
        lastLogFingerprint = "";
        return writeAll(ctx);
    }

    /** 写单个文件（供 Ops 推送播放器配置等场景复用）。成功返回 true。 */
    public static boolean writeText(File f, String content) {
        java.io.OutputStream out = null;
        try {
            File parent = f.getParentFile();
            if (parent != null && !parent.exists()) parent.mkdirs();
            out = new java.io.FileOutputStream(f);
            out.write(content.getBytes("UTF-8"));
            out.flush();
            return true;
        } catch (Throwable t) {
            Report.logQuiet("[!] 写文件失败 " + f + ": " + t);
            return false;
        } finally {
            if (out != null) try { out.close(); } catch (Throwable ignored) {}
        }
    }

    private static List<String> write(File dir, String name, String content) {
        List<String> r = new ArrayList<String>();
        File f = new File(dir, name);
        Writer w = null;
        try {
            w = new OutputStreamWriter(new FileOutputStream(f), "UTF-8");
            w.write(content);
            w.flush();
            r.add(f.getAbsolutePath());
        } catch (Throwable t) {
            Report.log("[!] 写 " + f + " 失败: " + t);
        } finally {
            if (w != null) try { w.close(); } catch (Throwable ignored) {}
        }
        return r;
    }

    /** 读文件字节。上限 32MB（防 agent 传一个上百 MB 的路径把 1GB 设备打 OOM）。 */
    public static final int MAX_READ_FILE = 32 * 1024 * 1024;

    public static byte[] readBytes(File f) {
        if (f == null || !f.exists() || f.isDirectory()) return null;
        long len = f.length();
        // procfs/sysfs 的 length() 是 0，但内容可读 → 不能因为 length==0 就直接返回空数组，
        // 那会让 HTTP 层把"读到 0 字节"当成成功。统一走流式读，读到 EOF 为止。
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream(
                    (int) Math.min(Math.max(len, 8192), MAX_READ_FILE));
            byte[] buf = new byte[65536];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                if (total + n > MAX_READ_FILE) {
                    bo.write(buf, 0, MAX_READ_FILE - total);
                    Report.log("[!] readBytes 达到上限 " + MAX_READ_FILE + "，已截断: " + f);
                    break;
                }
                bo.write(buf, 0, n);
                total += n;
            }
            byte[] out = bo.toByteArray();
            return out.length == 0 ? null : out;   // 空 = 读不到内容，让上层报 500 而不是 200+0字节
        } catch (Throwable t) {
            Report.log("[!] readBytes " + f + ": " + t);
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------ 文本报告

    /** 给人看的判定摘要（也是屏幕第一页的内容）。10 秒缓存：它内部会跑 Flash.partitions 与多次 getprop。 */
    public static String humanSummary(Context ctx) {
        long now = System.currentTimeMillis();
        if (lastSummary != null && now - lastSummaryAt < 10000) return lastSummary;
        String s = buildSummary(ctx);
        lastSummary = s;
        lastSummaryAt = now;
        return s;
    }

    private static String buildSummary(Context ctx) {
        StringBuilder sb = new StringBuilder();
        JSONObject v = Report.section("verdict");
        JSONObject c = Report.section("certs");
        JSONObject p = Report.section("perms");
        JSONObject s = Report.section("selinux");
        JSONObject b = Report.section("binaries");
        JSONObject lp = Report.section("listenPorts");
        JSONObject ar = Report.section("adbResult");
        JSONObject n = Report.section("network");
        JSONObject bd = Report.section("build");

        sb.append("=========================================================\n");
        sb.append(" C1Pro Key 侦察判定结果\n");
        sb.append(" 生成时间: ").append(new java.util.Date()).append('\n');
        sb.append("=========================================================\n\n");

        sb.append("【设备】\n");
        sb.append("  型号      : ").append(bd.optString("MODEL")).append('\n');
        sb.append("  设备/板子 : ").append(bd.optString("DEVICE")).append(" / ").append(bd.optString("BOARD")).append('\n');
        sb.append("  厂商      : ").append(bd.optString("MANUFACTURER")).append(" / ").append(bd.optString("BRAND")).append('\n');
        sb.append("  指纹      : ").append(bd.optString("FINGERPRINT")).append('\n');
        sb.append("  Android   : ").append(bd.optString("RELEASE")).append(" (SDK ")
                .append(bd.optInt("SDK_INT")).append(")  安全补丁 ")
                .append(bd.optString("SECURITY_PATCH")).append('\n');
        sb.append("  内核      : ").append(bd.optString("KERNEL")).append('\n');
        sb.append("  构建标签  : ").append(bd.optString("TAGS")).append("  类型 ")
                .append(bd.optString("TYPE")).append('\n');
        sb.append("  ABI       : ").append(bd.optJSONArray("SUPPORTED_ABIS")).append('\n');
        sb.append("  内存/屏幕 : ").append(Report.section("hardware").optLong("totalMemMB"))
                .append("MB / ").append(Report.section("hardware").optInt("screenW"))
                .append('x').append(Report.section("hardware").optInt("screenH")).append('\n');
        sb.append('\n');

        sb.append("【网络】\n");
        sb.append("  本机 IPv4 : ").append(n.optJSONArray("ipv4All")).append('\n');
        sb.append("  Wi-Fi     : ").append(n.optString("wifiIp")).append("  SSID ")
                .append(n.optString("ssid")).append('\n');
        sb.append("  HTTP 服务 : 端口 ").append(App.httpPort).append("（/stage 取全量 JSON）\n");
        sb.append("  UDP 信标  : 端口 ").append(App.udpPort).append("（agent 监听即可自动发现）\n");
        sb.append('\n');

        sb.append("【★ 判决性结果 ★】\n");
        sb.append("  平台证书 == AOSP testkey : ")
                .append(yesno(c.optBoolean("platformIsAospTestkey"))).append('\n');
        sb.append("      平台证书 SHA-256 = ").append(c.optJSONArray("platformSha256")).append('\n');
        sb.append("      AOSP 参考值      = ").append(Recon.AOSP_PLATFORM_SHA256).append('\n');
        sb.append("  本 APK 是平台密钥签名 : ")
                .append(yesno(c.optBoolean("selfSignedWithAospPlatform"))).append('\n');
        sb.append("      本 APK SHA-256   = ").append(c.optJSONArray("selfSha256")).append('\n');
        sb.append("  OTA 证书 == AOSP testkey : ")
                .append(yesno(c.optBoolean("otaIsAospTestkey"))).append('\n');
        sb.append("      OTA 证书明细 = ").append(c.optJSONArray("otaCerts")).append('\n');
        sb.append("  signature 权限已授予 : ").append(p.optInt("signatureGranted"))
                .append('/').append(p.optInt("signatureTotal")).append('\n');
        sb.append("      明细 = ").append(p.optJSONObject("detail")).append('\n');
        sb.append("  SELinux : ").append(s.optString("getenforceOut"))
                .append("  (enforce=").append(s.optString("enforceRaw")).append(")\n");
        sb.append("  app 能 exec /system/bin : ").append(yesno(s.optBoolean("execWorks"))).append('\n');
        sb.append("  发现 su : ").append(b.optBoolean("hasSu") ? ("是 → " + b.optJSONArray("suFound")) : "否").append('\n');
        sb.append("  ro.debuggable = ").append(Shell.getprop("ro.debuggable"))
                .append("   ro.secure = ").append(Shell.getprop("ro.secure"))
                .append("   ro.adb.secure = ").append(Shell.getprop("ro.adb.secure")).append('\n');
        sb.append("  adb_enabled(设置项) = ").append(ar.optInt("adbEnabledSetting", -1)).append('\n');
        sb.append("  LISTEN 端口 = ").append(lp.optJSONArray("all")).append('\n');
        sb.append("  5555 在听? ").append(yesno(lp.optBoolean("has5555")))
                .append("   3268 在听? ").append(yesno(lp.optBoolean("has3268"))).append('\n');
        sb.append('\n');

        sb.append("【ADB 开启结果】\n");
        sb.append("  成功: ").append(yesno(ar.optBoolean("success"))).append('\n');
        if (ar.optBoolean("success")) {
            sb.append("  >>> 在电脑上执行: ").append(ar.optString("connectHint")).append('\n');
        }
        org.json.JSONArray att = ar.optJSONArray("attempts");
        if (att != null) for (int i = 0; i < att.length(); i++) {
            JSONObject a = att.optJSONObject(i);
            if (a == null) continue;
            sb.append("   - ").append(a.optString("name")).append(" : ")
                    .append(a.optBoolean("ok") ? "成功" : "失败").append('\n');
            sb.append("       ").append(a.optString("detail")).append('\n');
        }
        sb.append('\n');

        sb.append("【当前能力】\n");
        sb.append("  ").append(Ops.capabilityLine(ctx)).append('\n');
        sb.append("  ").append(Ops.capabilities(ctx)).append('\n');
        sb.append('\n');

        sb.append("【推荐路线】\n");
        org.json.JSONArray routes = v.optJSONArray("routes");
        if (routes != null) for (int i = 0; i < routes.length(); i++) {
            sb.append("  ").append(routes.optString(i)).append('\n');
        }
        sb.append('\n');

        sb.append("【工程/工厂 Activity 靶子（前 40 个）】\n");
        org.json.JSONArray eng = Report.section("components").optJSONArray("engineerActivities");
        if (eng != null) for (int i = 0; i < Math.min(eng.length(), 40); i++) {
            JSONObject a = eng.optJSONObject(i);
            if (a == null) continue;
            sb.append("  ").append(a.optString("pkg")).append('/').append(a.optString("activity"))
                    .append("  exported=").append(a.optBoolean("exported"))
                    .append(" enabled=").append(a.optBoolean("enabled")).append('\n');
        }
        sb.append('\n');

        sb.append("【分区】\n");
        JSONObject pt = Flash.partitions(ctx);
        org.json.JSONArray nodes = pt.optJSONArray("knownNodes");
        if (nodes != null) for (int i = 0; i < nodes.length(); i++) {
            JSONObject j = nodes.optJSONObject(i);
            if (j == null) continue;
            sb.append("  ").append(j.optString("name")).append(" -> ").append(j.optString("real")).append('\n');
        }
        sb.append('\n');

        sb.append("【报告文件位置】\n");
        sb.append("  U 盘插回电脑后，本目录（Android/data/com.c1pro.key/files/）下：\n");
        sb.append("    report.json                  全量 JSON（给 agent 解析）\n");
        sb.append("    report-log.txt               完整运行日志\n");
        sb.append("    00-先看这个-判定结果.txt      本文件\n");
        sb.append("    packages.txt                 全部已安装包\n");
        sb.append("    props.txt                    全部系统属性\n");
        sb.append("    AGENT-README.txt             给电脑 agent 的接口说明\n");
        sb.append("=========================================================\n");
        return sb.toString();
    }

    private static String yesno(boolean b) {
        return b ? "是 ✔" : "否 ✘";
    }

    public static String packageText(Context ctx) {
        StringBuilder sb = new StringBuilder();
        sb.append("# pkg | system | enabled | version | path\n");
        for (Pkg.PackageLite p : Pkg.list(ctx)) {
            sb.append(p.pkg).append(" | ").append(p.system ? "sys" : "usr")
                    .append(" | ").append(p.enabled ? "on" : "OFF")
                    .append(" | ").append(p.version).append(" | ").append(p.path).append('\n');
        }
        return sb.toString();
    }

    public static String propsText() {
        StringBuilder sb = new StringBuilder();
        java.util.Map<String, String> all = Shell.getpropAll();
        if (all.isEmpty()) {
            sb.append("# exec getprop 不可用，改用反射逐个读取\n");
            for (String k : new String[]{"ro.build.fingerprint", "ro.debuggable", "ro.secure",
                    "ro.adb.secure", "service.adb.tcp.port", "persist.adb.tcp.port",
                    "init.svc.adbd", "ro.hardware", "ro.board.platform"}) {
                sb.append(k).append('=').append(Shell.getprop(k)).append('\n');
            }
            return sb.toString();
        }
        List<String> keys = new ArrayList<String>(all.keySet());
        java.util.Collections.sort(keys);
        for (String k : keys) sb.append(k).append('=').append(all.get(k)).append('\n');
        return sb.toString();
    }

    /** 给电脑 agent 的接口说明，随报告一起落盘。 */
    public static String agentReadme(Context ctx) {
        StringBuilder sb = new StringBuilder();
        String ip = Net.primaryIp(ctx);
        sb.append("C1Pro Key —— 给电脑 agent 的接口说明\n");
        sb.append("====================================\n\n");
        sb.append("设备地址: ").append(ip).append(':').append(App.httpPort).append('\n');
        sb.append("访问令牌: ").append(RemoteService.token == null || RemoteService.token.isEmpty()
                ? "(未设置)" : RemoteService.token).append('\n');
        sb.append("          所有请求都要带 ?token=<令牌> 或 X-Token 头。\n");
        sb.append("          令牌也显示在投影仪屏幕顶部第三行，并随 UDP 广播一起发出。\n");
        sb.append("发现方式: ① 监听 UDP ").append(App.udpPort)
                .append(" 的广播（每 3 秒一个 JSON 包，svc=c1prokey，含 token）\n")
                .append("          ② mDNS 服务类型 _c1prokey._tcp.\n")
                .append("          ③ 读本 U 盘目录下的 report.json\n\n");
        sb.append("重要: GET /caps 里的 reconDone 为 false 时，各字段是空的，\n");
        sb.append("      不能把 false 当成「设备真的没有该能力」。\n\n");
        sb.append("GET  /                HTML 状态页（浏览器可直接看）\n");
        sb.append("GET  /stage           全量 JSON 报告 + 日志（最重要）\n");
        sb.append("GET  /caps            当前能力快照（先看这个，决定能干什么）\n");
        sb.append("GET  /state           实时状态：能力/端口/前台Activity/窗口树/辅助服务\n");
        sb.append("GET  /verdict         判定摘要 JSON\n");
        sb.append("GET  /summary.txt     判定摘要（纯文本，人看）\n");
        sb.append("GET  /log             运行日志（纯文本）\n");
        sb.append("GET  /props           全部系统属性\n");
        sb.append("GET  /packages        全部已安装包（文本）\n");
        sb.append("GET  /packages.json   全部已安装包（JSON）\n");
        sb.append("GET  /ports           LISTEN 端口\n");
        sb.append("GET  /partitions      分区表\n");
        sb.append("GET  /firmware        固件/OTA 相关信息\n");
        sb.append("GET  /screenshot.png  截屏（T1 SurfaceControl / T2 MediaProjection / T3 screencap）\n");
        sb.append("GET  /stream?fps=2    MJPEG 持续推流\n");
        sb.append("GET  /logcat?n=500&filter=\n");
        sb.append("GET  /dumpsys?what=   dumpsys\n");
        sb.append("GET  /file?path=      读文件；path 是目录时返回目录列表\n");
        sb.append("GET  /files           列出所有可写目录及其中的文件\n");
        sb.append("GET  /a11y            辅助服务状态\n");
        sb.append("GET  /window?max=800  当前窗口节点树（比截屏更精确，含 bounds/clickable）\n");
        sb.append("GET  /windows         所有窗口\n");
        sb.append("GET  /sections        屏幕上的 20 个板块名\n");
        sb.append("GET  /installresults  安装/卸载回调结果\n");
        sb.append("GET  /report/save     立刻把报告写到所有可写目录（含 U 盘）\n\n");
        sb.append("POST /auto            一键跑完整流程（侦察→开辅助→调优→开ADB→写报告），异步 202\n");
        sb.append("POST /recon           只重跑侦察，异步 202\n");
        sb.append("POST /adb/enable[?aggressive=1]  跑开 ADB 的全部尝试，异步 202；轮询 GET /caps 看 adbListening\n");
        sb.append("                      aggressive=1 才会跑 A7（盲写厂商 persist.* 属性，会先记录原值，有风险）\n");
        sb.append("POST /adb/restore-props  回滚 A7 写过的属性\n");
        sb.append("POST /dns[?host=dns.adguard-dns.com]  设置全局去广告 DNS（Android 9 内置 Private DNS/DoT，\n");
        sb.append("                      零安装零 root）。host=off 恢复自动。GKD 全线只出 arm64/x86_64，\n");
        sb.append("                      本机 32 位装不上，所以去广告只能走 DNS 层。\n");
        sb.append("POST /hdmi[?id=HW1]     切到 HDMI 输入（TvInputFramework passthrough）。\n");
        sb.append("                      组件名由侦察探测；全失败说明本机 HDMI 是硬件直通，请用遥控器「信源」键\n");
        sb.append("GET  /tvbox.json        内置 TVBox/FongMi 多仓配置（走 loopback，不依赖任何外部主机）\n");
        sb.append("GET  /t                 同上的**极短别名**（遥控器手敲只需 17 字符）\n");
        sb.append("GET  /tvbox-cms.json    内置主线路：纯 type=1 采集站，**不挂 spider jar**\n");
        sb.append("                      → 播放器「配置地址」填 http://127.0.0.1:").append(App.httpPort).append("/tvbox.json\n");
        sb.append("POST /fongmi/push[?type=1]  把配置地址送进播放器：写剪贴板 + 落盘 U 盘；\n");
        sb.append("                      type=1 时再用辅助服务 ACTION_SET_TEXT **直接填进当前焦点输入框**\n");
        sb.append("                      （先在播放器里点进「配置地址」输入框，再调本接口 —— 省掉遥控器逐字敲）\n");
        sb.append("POST /home[?pkg=]       默认桌面管理：列出所有 HOME 候选 + 试 set-home-activity + **回读确认**。\n");
        sb.append("                      注意该命令需 shell uid，本 APK 以 app uid 跑大概率被拒；\n");
        sb.append("                      且国产固件常出现「打印 Success 但 HOME 仍指原厂桌面」，所以必须看 ok 字段。\n");
        sb.append("                      失败时返回三条出路（人工选择器 / HomeKeyService 重定向 / 禁用原厂桌面）\n");
        sb.append("POST /exec?cmd=[&su=1] 执行 shell（app uid；su=1 才用 root 再跑一遍）\n");
        sb.append("POST /setprop?key=&val=      设置系统属性（permissive 或有 su 时可成）\n");
        sb.append("POST /settings/put?ns=global|secure|system&key=&val=\n");
        sb.append("POST /key?code=&times=&gap=  按键（名字或数字，如 HOME / 4 / DPAD_CENTER）\n");
        sb.append("POST /tap?x=&y=       点击\n");
        sb.append("POST /swipe?x1=&y1=&x2=&y2=&ms=\n");
        sb.append("POST /text?s=         输入文本\n");
        sb.append("POST /launch?pkg=     启动应用\n");
        sb.append("POST /stop?pkg=       强停应用\n");
        sb.append("POST /disable?pkg=    冻结系统应用（可逆）\n");
        sb.append("POST /enable?pkg=     解冻\n");
        sb.append("POST /uninstall?pkg=  卸载\n");
        sb.append("POST /upload?name=x.apk   推文件到设备（body 为原始字节，上限 256MB）\n");
        sb.append("POST /install?name=x.apk  安装已推上来的文件（也可 path= 或直接把 APK 放 body）\n");
        sb.append("POST /a11y/enable     用 WRITE_SECURE_SETTINGS 打开辅助服务\n");
        sb.append("POST /a11y/click?text=&switchOnly=1   按文本自动点击（拨被隐藏的开关）\n");
        sb.append("POST /a11y/autoclick?on=0|1           开关「自动确认弹窗」\n");
        sb.append("POST /tune            关屏保/常亮/允许未知来源等一次性调优\n");
        sb.append("POST /screen/on       唤醒屏幕并设为常亮\n");
        sb.append("POST /screen/auth     拉起 MediaProjection 授权（辅助服务会自动点「立即开始」）\n");
        sb.append("POST /open?what=dev|a11y|wifi|settings|about|apps|home|display|security|storage|bluetooth|<action>\n");
        sb.append("POST /activity?pkg=&cls=  启动任意 Activity（含被隐藏的工程页）\n");
        sb.append("POST /reboot?to=recovery|bootloader|''\n");
        sb.append("POST /ota/verify?name=x.zip   校验 OTA 包签名（不重启，刷机前必做）\n");
        sb.append("POST /ota/install?name=x.zip&confirm=YES-I-UNDERSTAND   刷入（会重启进 recovery）\n");
        sb.append("POST /backup?part=boot|all    有 su 时 dd 备份分区到可写目录\n");
        sb.append("POST /token?set=xxx   设置访问令牌（空=局域网免鉴权）\n");
        sb.append("POST /shutdown        停止本服务（收尾）\n\n");
        sb.append("当前能力: ").append(Ops.capabilityLine(ctx)).append('\n');
        return sb.toString();
    }
}

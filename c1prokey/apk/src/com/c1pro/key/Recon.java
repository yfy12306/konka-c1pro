package com.c1pro.key;

import android.app.ActivityManager;
import android.content.Context;
import android.content.pm.ActivityInfo;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.pm.Signature;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.StatFs;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.WindowManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.InputStream;
import java.security.MessageDigest;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.Enumeration;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.regex.Pattern;
import java.util.zip.ZipEntry;
import java.util.zip.ZipFile;

/**
 * Stage 0：零权限侦察。
 * 目标是在不改动任何东西的前提下，判定后面四条路（signature 权限 / setprop / 工程 Activity / 自制 OTA）
 * 各自是否成立。所有结果写进 Report.data。
 */
public final class Recon {

    // ---- AOSP 公开测试密钥指纹（本机已从 aosp-mirror/platform_build 取出并计算）----
    public static final String AOSP_PLATFORM_SHA256 =
            "c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8";
    public static final String AOSP_TESTKEY_SHA256 =
            "a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc";
    public static final String AOSP_MEDIA_SHA256 =
            "465983f7791f2abeb43ea2cbdc7f21a8260b72bc08a55c839fc1a43bc741a81e";
    public static final String AOSP_SHARED_SHA256 =
            "28bbfe4a7b97e74681dc55c2fbb6ccb8d6c74963733f6af6ae74d8c3a6e879fd";

    private static final Pattern ENGINEER = Pattern.compile(
            "(?i)(engineer|factory|factorytest|\\bftm\\b|hwtest|burnin|aging|backdoor|"
                    + "servicemenu|testmode|adbdebug|usbdebug|develop)");
    private static final Pattern UPDATE_PKG = Pattern.compile("(?i)(update|ota|upgrade|fota|recovery)");
    private static final Pattern TVIN_PKG = Pattern.compile("(?i)(tvinput|livetv|hdmi|tv\\.input|dtmb|atsc|source)");

    /** 防止服务与界面同时触发侦察（JSONObject 非线程安全）。 */
    private static final Object LOCK = new Object();
    private static volatile boolean running = false;

    public static void run(Context ctx) {
        synchronized (LOCK) {
            if (running) {
                Report.log("[i] 侦察已在进行中，跳过本次重复触发");
                return;
            }
            running = true;
        }
        try {
            runInner(ctx);
        } finally {
            running = false;
        }
    }

    public static boolean isRunning() {
        return running;
    }

    private static void runInner(Context ctx) {
        long t0 = System.currentTimeMillis();
        Report.log("========== Stage 0 侦察开始 ==========");
        safe("build", new Task() { public void run(Context c) { build(c); } }, ctx);
        safe("certs", new Task() { public void run(Context c) { certs(c); } }, ctx);
        safe("selinux", new Task() { public void run(Context c) { selinux(c); } }, ctx);
        safe("props", new Task() { public void run(Context c) { props(c); } }, ctx);
        safe("adbState", new Task() { public void run(Context c) { adbState(c); } }, ctx);
        safe("listenPorts", new Task() { public void run(Context c) { listenPorts(c); } }, ctx);
        safe("perms", new Task() { public void run(Context c) { perms(c); } }, ctx);
        safe("binaries", new Task() { public void run(Context c) { binaries(c); } }, ctx);
        safe("initRc", new Task() { public void run(Context c) { initRc(c); } }, ctx);
        safe("components", new Task() { public void run(Context c) { components(c); } }, ctx);
        safe("packages", new Task() { public void run(Context c) { packages(c); } }, ctx);
        safe("hardware", new Task() { public void run(Context c) { hardware(c); } }, ctx);
        safe("network", new Task() { public void run(Context c) { network(c); } }, ctx);
        safe("storage", new Task() { public void run(Context c) { storage(c); } }, ctx);
        safe("mounts", new Task() { public void run(Context c) { mounts(c); } }, ctx);
        safe("hdmi", new Task() { public void run(Context c) { hdmi(c); } }, ctx);
        safe("cast", new Task() { public void run(Context c) { cast(c); } }, ctx);
        safe("verdict", new Task() { public void run(Context c) { verdict(c); } }, ctx);
        Report.put("meta", "reconMs", System.currentTimeMillis() - t0);
        done = true;
        Report.put("meta", "reconDone", true);
        Report.put("meta", "reconAt", System.currentTimeMillis());
        Report.log("========== Stage 0 侦察结束 (" + (System.currentTimeMillis() - t0) + " ms) ==========");
    }

    /** 侦察是否跑完。agent 必须先看这个：没跑完时各 section 是空的，不能当成"没有"。 */
    private static volatile boolean done = false;

    public static boolean isDone() {
        return done;
    }

    private interface Task { void run(Context c); }

    private static void safe(String name, Task t, Context c) {
        try {
            t.run(c);
        } catch (Throwable e) {
            Report.log("[!] " + name + " 失败: " + e);
            Report.put(name, "_error", e.getClass().getSimpleName() + ": " + e.getMessage());
        }
    }

    // ------------------------------------------------------------------ build

    private static void build(Context ctx) {
        JSONObject o = Report.section("build");
        put(o, "MODEL", Build.MODEL);
        put(o, "DEVICE", Build.DEVICE);
        put(o, "PRODUCT", Build.PRODUCT);
        put(o, "BOARD", Build.BOARD);
        put(o, "HARDWARE", Build.HARDWARE);
        put(o, "BRAND", Build.BRAND);
        put(o, "MANUFACTURER", Build.MANUFACTURER);
        put(o, "DISPLAY", Build.ID);
        put(o, "FINGERPRINT", Build.FINGERPRINT);
        put(o, "TAGS", Build.TAGS);
        put(o, "TYPE", Build.TYPE);
        put(o, "USER", Build.USER);
        put(o, "HOST", Build.HOST);
        put(o, "SDK_INT", Build.VERSION.SDK_INT);
        put(o, "RELEASE", Build.VERSION.RELEASE);
        put(o, "SECURITY_PATCH", Build.VERSION.SECURITY_PATCH);
        put(o, "INCREMENTAL", Build.VERSION.INCREMENTAL);
        put(o, "SUPPORTED_ABIS", new JSONArray(Arrays.asList(Build.SUPPORTED_ABIS)));
        put(o, "KERNEL", System.getProperty("os.version"));
        String pv = Shell.readFile("/proc/version", 1024);
        if (pv != null) put(o, "procVersion", pv.trim());
        put(o, "bootloader", Build.BOOTLOADER);
        put(o, "radio", Build.getRadioVersion());
        // 从版本号里读出的关键判定
        String tags = Build.TAGS == null ? "" : Build.TAGS;
        put(o, "isTestKeys", tags.contains("test-keys"));
        put(o, "isUserBuild", "user".equals(Build.TYPE));
        Report.log("Build: " + Build.FINGERPRINT);
        Report.log("  TAGS=" + Build.TAGS + "  TYPE=" + Build.TYPE + "  SDK=" + Build.VERSION.SDK_INT
                + "  patch=" + Build.VERSION.SECURITY_PATCH);
    }

    // ------------------------------------------------------------------ certs

    private static void certs(Context ctx) {
        JSONObject o = Report.section("certs");
        PackageManager pm = ctx.getPackageManager();

        // ① 平台证书：framework 包（android）自己的签名
        JSONArray plat = new JSONArray();
        boolean platMatch = false;
        try {
            PackageInfo pi = pm.getPackageInfo("android", PackageManager.GET_SIGNATURES);
            if (pi.signatures != null) {
                for (Signature s : pi.signatures) {
                    String h = sha256(s.toByteArray());
                    plat.put(h);
                    if (AOSP_PLATFORM_SHA256.equals(h)) platMatch = true;
                    Report.log("平台证书(android) SHA-256 = " + h);
                }
            }
        } catch (Throwable t) {
            Report.log("[!] 读 android 包签名失败: " + t);
            put(o, "platformError", String.valueOf(t));
        }
        put(o, "platformSha256", plat);
        put(o, "platformIsAospTestkey", platMatch);

        // ② 交叉验证：直接解析 framework-res.apk
        try {
            PackageInfo fai = pm.getPackageArchiveInfo("/system/framework/framework-res.apk",
                    PackageManager.GET_SIGNATURES);
            if (fai != null && fai.signatures != null && fai.signatures.length > 0) {
                String h = sha256(fai.signatures[0].toByteArray());
                put(o, "frameworkResSha256", h);
                put(o, "frameworkResIsAospTestkey", AOSP_PLATFORM_SHA256.equals(h));
                Report.log("framework-res.apk SHA-256 = " + h);
            }
        } catch (Throwable t) {
            put(o, "frameworkResError", String.valueOf(t));
        }

        // ③ 本机 APK 自己的签名（用于确认签名变体是否生效）
        try {
            PackageInfo self = pm.getPackageInfo(ctx.getPackageName(), PackageManager.GET_SIGNATURES);
            JSONArray mine = new JSONArray();
            boolean selfPlat = false;
            for (Signature s : self.signatures) {
                String h = sha256(s.toByteArray());
                mine.put(h);
                if (AOSP_PLATFORM_SHA256.equals(h)) selfPlat = true;
            }
            put(o, "selfSha256", mine);
            put(o, "selfSignedWithAospPlatform", selfPlat);
            Report.log("本 APK 签名 SHA-256 = " + mine + (selfPlat ? "  ← AOSP platform testkey ✔" : "  ← 非平台密钥"));
        } catch (Throwable t) {
            put(o, "selfError", String.valueOf(t));
        }

        // ④ OTA 证书：决定"自制 OTA 包"这条路是否成立
        String[] otaPaths = {
                "/system/etc/security/otacerts.zip",
                "/product/etc/security/otacerts.zip",
                "/vendor/etc/security/otacerts.zip",
                "/system/etc/security/ota.crt",
                "/res/keys/otacert",
        };
        JSONArray otaHashes = new JSONArray();
        boolean otaMatch = false;
        for (String p : otaPaths) {
            if (!Shell.exists(p)) continue;
            if (p.endsWith(".zip")) {
                // ZipFile 必须在 finally 里关；单个 entry 解析失败不能中断整个 zip 的检查，
                // 否则会漏掉真正的 OTA 证书 → otaIsAospTestkey 误判为 false（判决性字段）
                ZipFile z = null;
                try {
                    z = new ZipFile(p);
                    Enumeration<? extends ZipEntry> en = z.entries();
                    while (en.hasMoreElements()) {
                        ZipEntry e = en.nextElement();
                        if (e.isDirectory()) continue;
                        InputStream in = null;
                        try {
                            in = z.getInputStream(e);
                            CertificateFactory cf = CertificateFactory.getInstance("X.509");
                            X509Certificate c = (X509Certificate) cf.generateCertificate(in);
                            String h = sha256(c.getEncoded());
                            JSONObject item = new JSONObject();
                            item.put("path", p + "!" + e.getName());
                            item.put("sha256", h);
                            item.put("subject", c.getSubjectDN().toString());
                            item.put("isAospTestkey", AOSP_TESTKEY_SHA256.equals(h));
                            item.put("isAospPlatform", AOSP_PLATFORM_SHA256.equals(h));
                            otaHashes.put(item);
                            if (AOSP_TESTKEY_SHA256.equals(h) || AOSP_PLATFORM_SHA256.equals(h)) {
                                otaMatch = true;
                            }
                            Report.log("OTA 证书 " + p + "!" + e.getName() + " SHA-256 = " + h);
                        } catch (Throwable perEntry) {
                            JSONObject item = new JSONObject();
                            item.put("path", p + "!" + e.getName());
                            item.put("error", String.valueOf(perEntry));
                            otaHashes.put(item);
                            Report.log("[!] OTA 证书条目 " + e.getName() + " 解析失败（继续看其它条目）: "
                                    + perEntry);
                        } finally {
                            if (in != null) try { in.close(); } catch (Throwable ignored) {}
                        }
                    }
                } catch (Throwable t) {
                    Report.log("[!] 打开 " + p + " 失败: " + t);
                    JSONObject item = new JSONObject();
                    try {
                        item.put("path", p);
                        item.put("error", String.valueOf(t));
                        otaHashes.put(item);
                    } catch (Throwable ignored) {}
                } finally {
                    if (z != null) try { z.close(); } catch (Throwable ignored) {}
                }
            } else {
                InputStream in = null;
                try {
                    in = new java.io.FileInputStream(p);
                    CertificateFactory cf = CertificateFactory.getInstance("X.509");
                    X509Certificate c = (X509Certificate) cf.generateCertificate(in);
                    String h = sha256(c.getEncoded());
                    JSONObject item = new JSONObject();
                    item.put("path", p);
                    item.put("sha256", h);
                    item.put("isAospTestkey", AOSP_TESTKEY_SHA256.equals(h));
                    otaHashes.put(item);
                    if (AOSP_TESTKEY_SHA256.equals(h)) otaMatch = true;
                    Report.log("OTA 证书 " + p + " SHA-256 = " + h);
                } catch (Throwable t) {
                    Report.log("[!] 解析 " + p + " 失败: " + t);
                } finally {
                    if (in != null) try { in.close(); } catch (Throwable ignored) {}
                }
            }
        }
        put(o, "otaCerts", otaHashes);
        put(o, "otaIsAospTestkey", otaMatch);
        put(o, "otaCertsFound", otaHashes.length() > 0);

        // ⑤ 列出 /system/etc/security 下所有文件，便于人工判断
        JSONArray sec = new JSONArray();
        File d = new File("/system/etc/security");
        if (d.isDirectory()) {
            String[] fs = d.list();
            if (fs != null) for (String f : fs) sec.put(f);
        }
        put(o, "systemEtcSecurity", sec);

        Report.log(">>> 判定：平台证书==AOSP testkey ? " + platMatch
                + " ; OTA 证书==AOSP testkey ? " + otaMatch);
    }

    // ---------------------------------------------------------------- selinux

    private static void selinux(Context ctx) {
        JSONObject o = Report.section("selinux");
        String enforce = Shell.readFile("/sys/fs/selinux/enforce", 8);
        if (enforce != null) {
            enforce = enforce.trim();
            put(o, "enforceRaw", enforce);
            put(o, "permissive", "0".equals(enforce));
            Report.log("SELinux /sys/fs/selinux/enforce = " + enforce
                    + ("0".equals(enforce) ? "  ← PERMISSIVE（setprop 路线可行）" : "  ← enforcing"));
        } else {
            put(o, "enforceRaw", "unreadable");
        }
        Shell.Res r = Shell.run(new String[]{"/system/bin/getenforce"}, 6000);
        put(o, "getenforceExit", r.exit);
        put(o, "getenforceOut", r.out.trim());
        put(o, "getenforceErr", Shell.trunc(r.err, 200));
        put(o, "execWorks", r.ran);
        if (r.ran) Report.log("getenforce -> " + r.out.trim() + " (exec 可用)");
        else Report.log("[!] exec /system/bin/getenforce 不可用: " + r.err);
        put(o, "roBuildSelinux", Shell.getprop("ro.build.selinux"));
        put(o, "roBootSelinux", Shell.getprop("ro.boot.selinux"));
        put(o, "roBootVerifiedBoot", Shell.getprop("ro.boot.verifiedbootstate"));
        put(o, "roBootFlashLocked", Shell.getprop("ro.boot.flash.locked"));
        put(o, "roDebuggable", Shell.getprop("ro.debuggable"));
        put(o, "roSecure", Shell.getprop("ro.secure"));
        put(o, "roAdbSecure", Shell.getprop("ro.adb.secure"));
        // 我们的进程上下文
        put(o, "myContext", Shell.readFile("/proc/self/attr/current", 256));
    }

    // ------------------------------------------------------------------ props

    private static void props(Context ctx) {
        JSONObject o = Report.section("props");
        Map<String, String> all = Shell.getpropAll();
        put(o, "count", all.size());
        put(o, "execGetpropWorked", all.size() > 0);
        JSONObject interesting = new JSONObject();
        String[] keys = {
                "ro.debuggable", "ro.secure", "ro.adb.secure", "ro.build.fingerprint",
                "ro.build.type", "ro.build.tags", "ro.build.version.security_patch",
                "service.adb.tcp.port", "persist.adb.tcp.port", "persist.sys.adb.tcp.port",
                "persist.service.adb.enable", "persist.sys.usb.config", "sys.usb.config",
                "sys.usb.state", "persist.service.debuggable", "ro.factory.mode",
                "ro.hardware", "ro.board.platform", "ro.product.board", "ro.boot.hardware",
                "persist.sys.timezone", "ro.build.display.id", "ro.build.description",
                "ro.crypto.state", "ro.crypto.type", "selinux.reload_policy",
                "init.svc.adbd", "init.svc.zygote", "init.svc.surfaceflinger",
                "wifi.interface", "net.dns1", "net.gprs.local-ip",
                "ro.product.model", "ro.product.brand", "ro.product.manufacturer",
                "ro.product.device", "ro.product.name", "ro.vendor.build.fingerprint",
                "ro.odm.build.fingerprint", "ro.system.build.fingerprint",
                "persist.sys.factory.mode", "ro.factorytest", "ro.bootmode",
        };
        for (String k : keys) {
            String v = all.get(k);
            if (v == null) v = Shell.getprop(k);
            if (v != null && !v.isEmpty()) put(interesting, k, v);
        }
        put(o, "interesting", interesting);
        // 全量属性也存下来（可能几百条），供 /props 端点与报告文件使用
        JSONObject full = new JSONObject();
        for (Map.Entry<String, String> e : all.entrySet()) put(full, e.getKey(), e.getValue());
        put(o, "all", full);
        // 任何名字里带 adb / engineer / factory / debug 的属性都单独列出
        JSONObject suspicious = new JSONObject();
        for (Map.Entry<String, String> e : all.entrySet()) {
            String k = e.getKey().toLowerCase();
            if (k.contains("adb") || k.contains("engineer") || k.contains("factory")
                    || k.contains("debug") || k.contains("root") || k.contains("su_")) {
                put(suspicious, e.getKey(), e.getValue());
            }
        }
        put(o, "suspicious", suspicious);
        Report.log("getprop 共 " + all.size() + " 条；可疑项: " + suspicious);
    }

    // --------------------------------------------------------------- adbState

    private static void adbState(Context ctx) {
        JSONObject o = Report.section("adbState");
        int enabled = -1;
        try {
            enabled = Settings.Global.getInt(ctx.getContentResolver(), "adb_enabled", 0);
        } catch (Throwable t) {
            put(o, "readError", String.valueOf(t));
        }
        put(o, "adb_enabled", enabled);
        Report.log("Settings.Global.adb_enabled = " + enabled);
        for (String k : new String[]{"adb_wifi_enabled", "development_settings_enabled",
                "stay_on_while_plugged_in", "install_non_market_apps"}) {
            try {
                put(o, k, Settings.Global.getInt(ctx.getContentResolver(), k, -1));
            } catch (Throwable ignored) {
            }
        }
        try {
            put(o, "secure_install_non_market_apps",
                    Settings.Secure.getInt(ctx.getContentResolver(), "install_non_market_apps", -1));
        } catch (Throwable ignored) {
        }
        put(o, "service_adb_tcp_port", Shell.getprop("service.adb.tcp.port"));
        put(o, "persist_adb_tcp_port", Shell.getprop("persist.adb.tcp.port"));
        put(o, "init_svc_adbd", Shell.getprop("init.svc.adbd"));
        Report.log("adbd 服务状态 init.svc.adbd = " + Shell.getprop("init.svc.adbd")
                + " ; service.adb.tcp.port = '" + Shell.getprop("service.adb.tcp.port") + "'");
    }

    // ------------------------------------------------------------ listenPorts

    /** 读 /proc/net/tcp{,6}，列出所有 LISTEN 端口。也许 5555/3268 已经在听。 */
    private static void listenPorts(Context ctx) {
        JSONObject o = Report.section("listenPorts");
        TreeSet<Integer> tcp = parseProcNet("/proc/net/tcp");
        TreeSet<Integer> tcp6 = parseProcNet("/proc/net/tcp6");
        TreeSet<Integer> all = new TreeSet<Integer>(tcp);
        all.addAll(tcp6);
        put(o, "tcp", new JSONArray(new ArrayList<Integer>(tcp)));
        put(o, "tcp6", new JSONArray(new ArrayList<Integer>(tcp6)));
        put(o, "procNetReadable", Shell.readFile("/proc/net/tcp", 4096) != null);
        // 兜底：/proc/net/tcp 读不到时（SELinux 或内核配置），主动 connect 127.0.0.1 试探候选端口。
        // 连上 = 在听，被拒/超时 = 不在听。这是不依赖 /proc 的独立判据。
        JSONArray probe = new JSONArray();
        for (int port : AdbOpener.CANDIDATE_PORTS) {
            boolean open = portOpen(port);
            JSONObject j = new JSONObject();
            put(j, "port", port);
            put(j, "open", open);
            probe.put(j);
            if (open) all.add(port);
        }
        put(o, "loopbackProbe", probe);
        put(o, "all", new JSONArray(new ArrayList<Integer>(all)));
        put(o, "has5555", all.contains(5555));
        put(o, "has3268", all.contains(3268));
        Report.log("LISTEN 端口(/proc): " + tcp + " + " + tcp6 + " ; 回环试探后: " + all);
        if (all.contains(5555) || all.contains(3268)) {
            Report.log("★★★ 已经有 ADB 端口在监听！直接在电脑上 adb connect <本机IP>:"
                    + (all.contains(5555) ? 5555 : 3268));
        }
    }

    /** 主动连 127.0.0.1:port，300ms 超时。连上=在听，被拒/超时=不在听。 */
    public static boolean portOpen(int port) {
        java.net.Socket s = null;
        try {
            s = new java.net.Socket();
            s.connect(new java.net.InetSocketAddress("127.0.0.1", port), 300);
            return true;
        } catch (Throwable t) {
            return false;
        } finally {
            if (s != null) try { s.close(); } catch (Throwable ignored) {}
        }
    }

    private static TreeSet<Integer> parseProcNet(String path) {
        TreeSet<Integer> ports = new TreeSet<Integer>();
        String s = Shell.readFile(path, 512 * 1024);
        if (s == null) return ports;
        for (String line : s.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 4) continue;
            if (!"0A".equalsIgnoreCase(f[3])) continue;   // 0A = TCP_LISTEN
            try {
                String la = f[1];
                int c = la.lastIndexOf(':');
                if (c < 0) continue;
                ports.add(Integer.parseInt(la.substring(c + 1), 16));
            } catch (Throwable ignored) {
            }
        }
        return ports;
    }

    // ------------------------------------------------------------------ perms

    /** 逐个检查 signature 权限是否被授予 —— 这一个数字决定项目难度等级。 */
    public static final String[] SIG_PERMS = {
            "android.permission.WRITE_SECURE_SETTINGS",
            "android.permission.INJECT_EVENTS",
            "android.permission.INSTALL_PACKAGES",
            "android.permission.DELETE_PACKAGES",
            "android.permission.CHANGE_COMPONENT_ENABLED_STATE",
            "android.permission.READ_FRAME_BUFFER",
            "android.permission.READ_LOGS",
            "android.permission.DUMP",
            "android.permission.REBOOT",
            "android.permission.FORCE_STOP_PACKAGES",
            "android.permission.SET_ACTIVITY_WATCHER",
            "android.permission.START_ANY_ACTIVITY",
            "android.permission.PACKAGE_USAGE_STATS",
            "android.permission.CLEAR_APP_USER_DATA",
            "android.permission.WRITE_SETTINGS",
            "android.permission.MOUNT_UNMOUNT_FILESYSTEMS",
            "android.permission.CAPTURE_VIDEO_OUTPUT",
            "android.permission.DEVICE_POWER",
            "android.permission.INTERNAL_SYSTEM_WINDOW",
    };

    private static void perms(Context ctx) {
        JSONObject o = Report.section("perms");
        int granted = 0;
        JSONObject detail = new JSONObject();
        for (String p : SIG_PERMS) {
            boolean g = ctx.checkCallingOrSelfPermission(p) == PackageManager.PERMISSION_GRANTED;
            put(detail, p.substring(p.lastIndexOf('.') + 1), g);
            if (g) granted++;
        }
        put(o, "signatureGranted", granted);
        put(o, "signatureTotal", SIG_PERMS.length);
        put(o, "detail", detail);
        put(o, "uid", android.os.Process.myUid());
        put(o, "isSystemUid", android.os.Process.myUid() == 1000);
        Report.log(">>> signature 权限已授予 " + granted + "/" + SIG_PERMS.length + "  " + detail);
        // 普通权限
        JSONObject normal = new JSONObject();
        for (String p : new String[]{"android.permission.INTERNET",
                "android.permission.WRITE_EXTERNAL_STORAGE",
                "android.permission.READ_EXTERNAL_STORAGE",
                "android.permission.ACCESS_WIFI_STATE"}) {
            put(normal, p.substring(p.lastIndexOf('.') + 1),
                    ctx.checkCallingOrSelfPermission(p) == PackageManager.PERMISSION_GRANTED);
        }
        put(o, "normal", normal);
    }

    public static boolean has(Context ctx, String perm) {
        try {
            return ctx.checkCallingOrSelfPermission(perm) == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    // --------------------------------------------------------------- binaries

    private static void binaries(Context ctx) {
        JSONObject o = Report.section("binaries");
        String[] suPaths = {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/vendor/bin/su",
                "/system/sd/xbin/su", "/system/bin/failsafe/su", "/data/local/su",
                "/data/local/bin/su", "/data/local/xbin/su", "/su/bin/su", "/magisk/.core/bin/su"};
        JSONArray found = new JSONArray();
        for (String p : suPaths) if (Shell.exists(p)) found.put(p);
        put(o, "suFound", found);
        put(o, "hasSu", found.length() > 0);
        if (found.length() > 0) Report.log("★★★ 发现 su: " + found);

        String[] others = {"/system/bin/busybox", "/system/xbin/busybox", "/system/bin/sshd",
                "/system/bin/telnetd", "/system/bin/ssh", "/system/bin/nc", "/system/bin/toybox",
                "/system/bin/app_process", "/system/bin/app_process32", "/system/bin/setprop",
                "/system/bin/getprop", "/system/bin/settings", "/system/bin/pm", "/system/bin/cmd",
                "/system/bin/service", "/system/bin/dumpsys", "/system/bin/logcat",
                "/system/bin/input", "/system/bin/screencap", "/system/bin/reboot",
                "/vendor/bin/busybox", "/system/bin/rk_tools", "/system/bin/adb"};
        JSONArray present = new JSONArray();
        for (String p : others) if (Shell.exists(p)) present.put(p);
        put(o, "notable", present);

        // 目录全列表（截断），用于人工找厂商工程二进制
        JSONObject dirs = new JSONObject();
        for (String d : new String[]{"/system/bin", "/system/xbin", "/vendor/bin", "/sbin",
                "/system/sbin", "/odm/bin", "/product/bin"}) {
            File f = new File(d);
            if (!f.isDirectory()) continue;
            String[] list = f.list();
            if (list == null) continue;
            Arrays.sort(list);
            JSONArray a = new JSONArray(Arrays.asList(list));
            put(dirs, d, a);
            put(dirs, d + "_count", list.length);
        }
        put(o, "dirs", dirs);
        Report.log("二进制目录已枚举: " + dirs.length() / 2 + " 个目录");
    }

    // ----------------------------------------------------------------- initRc

    private static void initRc(Context ctx) {
        JSONObject o = Report.section("initRc");
        String[] kw = {"adb", "tcp", "engineer", "factory", "telnet", "ssh", "root",
                "debuggable", "selinux", "persist.", "usb.config"};
        JSONArray hits = new JSONArray();
        List<File> files = new ArrayList<File>();
        File root = new File("/");
        File[] rfs = root.listFiles();
        if (rfs != null) for (File f : rfs) {
            String n = f.getName();
            if (f.isFile() && n.endsWith(".rc")) files.add(f);
        }
        for (String d : new String[]{"/system/etc/init", "/vendor/etc/init", "/odm/etc/init",
                "/product/etc/init", "/system/etc"}) {
            File dir = new File(d);
            File[] fs = dir.listFiles();
            if (fs == null) continue;
            for (File f : fs) if (f.isFile() && f.getName().endsWith(".rc")) files.add(f);
        }
        put(o, "scannedFiles", files.size());
        int n = 0;
        for (File f : files) {
            if (n > 400) break;
            String s = Shell.readFile(f.getAbsolutePath(), 256 * 1024);
            if (s == null) continue;
            for (String line : s.split("\n")) {
                String low = line.toLowerCase();
                for (String k : kw) {
                    if (low.contains(k)) {
                        JSONObject h = new JSONObject();
                        put(h, "file", f.getAbsolutePath());
                        put(h, "line", Shell.trunc(line, 300));
                        hits.put(h);
                        n++;
                        break;
                    }
                }
                if (n > 400) break;
            }
        }
        put(o, "hits", hits);
        put(o, "hitCount", hits.length());
        Report.log("init rc 扫描 " + files.size() + " 个文件，命中 " + hits.length() + " 行");
        for (int i = 0; i < Math.min(hits.length(), 25); i++) {
            JSONObject h = hits.optJSONObject(i);
            if (h != null) Report.log("   " + h.optString("file") + " : " + h.optString("line"));
        }
    }

    // ------------------------------------------------------------- components

    private static void components(Context ctx) {
        JSONObject o = Report.section("components");
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> pis;
        boolean degraded = false;
        try {
            pis = pm.getInstalledPackages(PackageManager.GET_ACTIVITIES
                    | PackageManager.MATCH_DISABLED_COMPONENTS);
        } catch (Throwable t) {
            // TransactionTooLargeException：包太多，一次 binder 传不回来。
            // 不能就此放弃 —— 否则 engineerActivities 静默变空，"工程页靶子"板块和 P1 路线全丢，
            // 而且报告里分不清"没找到"和"查询失败"。逐包查作为兜底。
            Report.log("[!] 批量 getInstalledPackages(GET_ACTIVITIES) 失败，改逐包查询: " + t);
            degraded = true;
            pis = new ArrayList<PackageInfo>();
            try {
                for (PackageInfo base : pm.getInstalledPackages(0)) {
                    try {
                        pis.add(pm.getPackageInfo(base.packageName,
                                PackageManager.GET_ACTIVITIES
                                        | PackageManager.MATCH_DISABLED_COMPONENTS));
                    } catch (Throwable ignored) {
                        pis.add(base);
                    }
                }
            } catch (Throwable t2) {
                Report.log("[!] 逐包查询也失败: " + t2);
                try {
                    pis = pm.getInstalledPackages(0);
                } catch (Throwable t3) {
                    pis = new ArrayList<PackageInfo>();
                }
            }
        }
        put(o, "componentsDegraded", degraded);
        JSONArray engineer = new JSONArray();
        JSONArray updaters = new JSONArray();
        JSONArray tvinputs = new JSONArray();
        JSONArray launchers = new JSONArray();
        for (PackageInfo pi : pis) {
            String pkg = pi.packageName;
            if (UPDATE_PKG.matcher(pkg).find()) {
                JSONObject u = new JSONObject();
                put(u, "pkg", pkg);
                put(u, "version", pi.versionName);
                put(u, "system", (pi.applicationInfo != null
                        && (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0));
                updaters.put(u);
            }
            if (TVIN_PKG.matcher(pkg).find()) {
                JSONObject t = new JSONObject();
                put(t, "pkg", pkg);
                tvinputs.put(t);
            }
            if (pi.activities == null) continue;
            for (ActivityInfo ai : pi.activities) {
                String cls = ai.name == null ? "" : ai.name;
                if (ENGINEER.matcher(cls).find() || ENGINEER.matcher(pkg).find()) {
                    JSONObject a = new JSONObject();
                    put(a, "pkg", pkg);
                    put(a, "activity", cls);
                    put(a, "exported", ai.exported);
                    put(a, "enabled", ai.enabled);
                    put(a, "permission", ai.permission == null ? "" : ai.permission);
                    engineer.put(a);
                }
            }
        }
        put(o, "engineerActivities", engineer);
        put(o, "engineerCount", engineer.length());
        put(o, "updaterPackages", updaters);
        put(o, "tvInputPackages", tvinputs);
        put(o, "hasLiveTvFeature", pm.hasSystemFeature("android.software.live_tv"));
        put(o, "hasLeanbackFeature", pm.hasSystemFeature("android.software.leanback"));

        // 当前 HOME（默认桌面）
        try {
            android.content.Intent home = new android.content.Intent(android.content.Intent.ACTION_MAIN);
            home.addCategory(android.content.Intent.CATEGORY_HOME);
            List<android.content.pm.ResolveInfo> rs = pm.queryIntentActivities(home,
                    PackageManager.MATCH_DEFAULT_ONLY);
            JSONArray la = new JSONArray();
            for (android.content.pm.ResolveInfo ri : rs) {
                la.put(ri.activityInfo.packageName + "/" + ri.activityInfo.name);
            }
            put(o, "homeActivities", la);
        } catch (Throwable t) {
            put(o, "homeError", String.valueOf(t));
        }

        // 开发者选项 Activity 是否存在（ADBHelper 路线的前提）
        JSONArray dev = new JSONArray();
        String[] candidates = {
                "com.android.settings/.DevelopmentSettings",
                "com.android.settings/.Settings$DevelopmentSettingsActivity",
                "com.android.settings/.deviceinfo.DeviceAdminSettings",
        };
        for (String c : candidates) {
            try {
                android.content.Intent i = new android.content.Intent();
                i.setClassName(c.substring(0, c.indexOf('/')), c.substring(c.indexOf('/') + 1));
                android.content.pm.ResolveInfo ri = pm.resolveActivity(i, 0);
                dev.put(c + " -> " + (ri != null ? "RESOLVES" : "null"));
            } catch (Throwable t) {
                dev.put(c + " -> err " + t);
            }
        }
        try {
            android.content.Intent i = new android.content.Intent(
                    Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS);
            android.content.pm.ResolveInfo ri = pm.resolveActivity(i, 0);
            put(o, "devSettingsIntentResolves", ri != null);
            if (ri != null) {
                put(o, "devSettingsTarget",
                        ri.activityInfo.packageName + "/" + ri.activityInfo.name);
                Report.log("开发者选项 Intent 可解析 -> " + ri.activityInfo.packageName
                        + "/" + ri.activityInfo.name);
            } else {
                Report.log("[!] 开发者选项 Intent 无法解析（Activity 可能被删）");
            }
        } catch (Throwable t) {
            put(o, "devSettingsError", String.valueOf(t));
        }
        put(o, "devCandidates", dev);
        Report.log("工程/工厂 Activity 候选 " + engineer.length() + " 个；升级包 " + updaters.length()
                + " 个；TvInput 相关包 " + tvinputs.length() + " 个");
        for (int i = 0; i < Math.min(engineer.length(), 40); i++) {
            JSONObject a = engineer.optJSONObject(i);
            if (a != null) Report.log("   [靶子] " + a.optString("pkg") + "/" + a.optString("activity")
                    + " exported=" + a.optBoolean("exported") + " enabled=" + a.optBoolean("enabled"));
        }
    }

    // --------------------------------------------------------------- packages

    private static void packages(Context ctx) {
        JSONObject o = Report.section("packages");
        PackageManager pm = ctx.getPackageManager();
        List<PackageInfo> pis = pm.getInstalledPackages(0);
        JSONArray sys = new JSONArray(), user = new JSONArray();
        for (PackageInfo pi : pis) {
            boolean isSys = pi.applicationInfo != null
                    && (pi.applicationInfo.flags & ApplicationInfo.FLAG_SYSTEM) != 0;
            String line = pi.packageName + "|" + pi.versionName + "|"
                    + (pi.applicationInfo == null ? "?" : pi.applicationInfo.sourceDir);
            if (isSys) sys.put(line); else user.put(line);
        }
        put(o, "total", pis.size());
        put(o, "systemCount", sys.length());
        put(o, "userCount", user.length());
        put(o, "system", sys);
        put(o, "user", user);
        Report.log("已安装包 " + pis.size() + " 个（系统 " + sys.length() + " / 用户 " + user.length() + "）");
    }

    // --------------------------------------------------------------- hardware

    private static void hardware(Context ctx) {
        JSONObject o = Report.section("hardware");
        try {
            ActivityManager am = (ActivityManager) ctx.getSystemService(Context.ACTIVITY_SERVICE);
            ActivityManager.MemoryInfo mi = new ActivityManager.MemoryInfo();
            am.getMemoryInfo(mi);
            put(o, "totalMemMB", mi.totalMem / 1048576L);
            put(o, "availMemMB", mi.availMem / 1048576L);
            put(o, "lowMemory", mi.lowMemory);
        } catch (Throwable t) {
            put(o, "memError", String.valueOf(t));
        }
        try {
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm.getDefaultDisplay();
            DisplayMetrics dm = new DisplayMetrics();
            d.getRealMetrics(dm);
            put(o, "screenW", dm.widthPixels);
            put(o, "screenH", dm.heightPixels);
            put(o, "densityDpi", dm.densityDpi);
            put(o, "density", dm.density);
        } catch (Throwable t) {
            put(o, "displayError", String.valueOf(t));
        }
        try {
            StatFs sf = new StatFs("/data");
            put(o, "dataTotalMB", sf.getTotalBytes() / 1048576L);
            put(o, "dataFreeMB", sf.getAvailableBytes() / 1048576L);
        } catch (Throwable t) {
            put(o, "statfsError", String.valueOf(t));
        }
        String ci = Shell.readFile("/proc/cpuinfo", 8192);
        if (ci != null) put(o, "cpuinfo", Shell.trunc(ci, 3000));
        String meminfo = Shell.readFile("/proc/meminfo", 2048);
        if (meminfo != null) put(o, "meminfo", Shell.trunc(meminfo, 800));
        Report.log("硬件: RAM=" + o.optLong("totalMemMB") + "MB 屏幕=" + o.optInt("screenW")
                + "x" + o.optInt("screenH") + " /data=" + o.optLong("dataTotalMB") + "MB");
    }

    // ---------------------------------------------------------------- network

    private static void network(Context ctx) {
        JSONObject o = Report.section("network");
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null) {
                    int ip = wi.getIpAddress();
                    String ips = (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "."
                            + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
                    put(o, "wifiIp", ip == 0 ? "" : ips);
                    put(o, "ssid", wi.getSSID());
                    put(o, "bssid", wi.getBSSID());
                    put(o, "mac", wi.getMacAddress());
                    put(o, "rssi", wi.getRssi());
                    put(o, "linkSpeed", wi.getLinkSpeed());
                    if (ip != 0) Report.log("Wi-Fi IP = " + ips + "  SSID = " + wi.getSSID());
                }
                put(o, "wifiEnabled", wm.isWifiEnabled());
            }
        } catch (Throwable t) {
            put(o, "wifiError", String.valueOf(t));
        }
        JSONArray ifaces = new JSONArray();
        try {
            Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                JSONObject j = new JSONObject();
                put(j, "name", ni.getName());
                put(j, "up", ni.isUp());
                JSONArray addrs = new JSONArray();
                Enumeration<java.net.InetAddress> ea = ni.getInetAddresses();
                while (ea.hasMoreElements()) addrs.put(ea.nextElement().getHostAddress());
                put(j, "addrs", addrs);
                ifaces.put(j);
            }
        } catch (Throwable t) {
            put(o, "ifaceError", String.valueOf(t));
        }
        put(o, "interfaces", ifaces);
        String rt = Shell.readFile("/proc/net/route", 8192);
        if (rt != null) put(o, "routes", Shell.trunc(rt, 2000));
        String arp = Shell.readFile("/proc/net/arp", 8192);
        if (arp != null) put(o, "arp", Shell.trunc(arp, 2000));
        // 汇总所有 IPv4 地址，方便屏幕大字显示
        List<String> v4 = new ArrayList<String>();
        try {
            Enumeration<java.net.NetworkInterface> en = java.net.NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                java.net.NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<java.net.InetAddress> ea = ni.getInetAddresses();
                while (ea.hasMoreElements()) {
                    java.net.InetAddress a = ea.nextElement();
                    if (a instanceof java.net.Inet4Address && !a.isLoopbackAddress()) {
                        v4.add(ni.getName() + ":" + a.getHostAddress());
                    }
                }
            }
        } catch (Throwable ignored) {
        }
        put(o, "ipv4All", new JSONArray(v4));
        Report.log("本机 IPv4: " + v4);
    }

    // ---------------------------------------------------------------- storage

    private static void storage(Context ctx) {
        JSONObject o = Report.section("storage");
        JSONArray dirs = new JSONArray();
        try {
            File[] fs = ctx.getExternalFilesDirs(null);
            if (fs != null) for (File f : fs) {
                if (f == null) continue;
                JSONObject j = new JSONObject();
                put(j, "path", f.getAbsolutePath());
                put(j, "exists", f.exists());
                put(j, "canWrite", f.canWrite());
                // 侦察阶段不创建目录：Stage 0 的承诺是"不改动任何东西"。
                // 真正需要写的时候 ReportWriter.writableDirs() 会自己 mkdirs。
                dirs.put(j);
                Report.log("外部私有目录: " + f.getAbsolutePath()
                        + " exists=" + f.exists() + " writable=" + f.canWrite());
            }
        } catch (Throwable t) {
            put(o, "error", String.valueOf(t));
        }
        put(o, "appExternalDirs", dirs);
        JSONArray stor = new JSONArray();
        File s = new File("/storage");
        String[] list = s.list();
        if (list != null) for (String n : list) stor.put(n);
        put(o, "storageVolumes", stor);
        try {
            put(o, "externalStorageDir",
                    android.os.Environment.getExternalStorageDirectory().getAbsolutePath());
            put(o, "externalState", android.os.Environment.getExternalStorageState());
        } catch (Throwable ignored) {
        }
        Report.log("/storage 下的卷: " + stor);
    }

    // ----------------------------------------------------------------- mounts

    private static void mounts(Context ctx) {
        JSONObject o = Report.section("mounts");
        String m = Shell.readFile("/proc/mounts", 128 * 1024);
        if (m != null) {
            put(o, "procMounts", m);
            JSONArray byName = new JSONArray();
            for (String line : m.split("\n")) {
                if (line.contains("by-name") || line.contains("/dev/block")) byName.put(line);
            }
            put(o, "blockLines", byName);
        }
        // by-name 符号链接目录（刷机/备份要用）
        JSONArray names = new JSONArray();
        for (String d : new String[]{"/dev/block/by-name",
                "/dev/block/platform/ff290000.dwmmc/by-name",
                "/dev/block/platform/ff300000.sdhci/by-name",
                "/dev/block/platform/ff280000.sdhci/by-name"}) {
            File f = new File(d);
            String[] l = f.list();
            if (l == null) continue;
            Arrays.sort(l);
            JSONObject j = new JSONObject();
            put(j, "dir", d);
            put(j, "entries", new JSONArray(Arrays.asList(l)));
            names.put(j);
            Report.log("分区名目录 " + d + ": " + Arrays.asList(l));
        }
        put(o, "byNameDirs", names);
    }

    // ---------------------------------------------------------------- verdict

    /** 汇总判定，给出推荐路线。屏幕大字显示的就是这一段。 */
    private static void verdict(Context ctx) {
        JSONObject v = Report.section("verdict");
        JSONObject certs = Report.section("certs");
        JSONObject sel = Report.section("selinux");
        JSONObject perms = Report.section("perms");
        JSONObject bin = Report.section("binaries");
        JSONObject ports = Report.section("listenPorts");
        JSONObject adb = Report.section("adbState");

        boolean platKey = certs.optBoolean("platformIsAospTestkey", false);
        boolean otaKey = certs.optBoolean("otaIsAospTestkey", false);
        boolean permissive = sel.optBoolean("permissive", false)
                || "Permissive".equalsIgnoreCase(sel.optString("getenforceOut", ""));
        boolean hasSu = bin.optBoolean("hasSu", false);
        boolean adbListening = ports.optBoolean("has5555", false) || ports.optBoolean("has3268", false);
        int sigGranted = perms.optInt("signatureGranted", 0);
        boolean debuggable = "1".equals(Shell.getprop("ro.debuggable"));

        put(v, "platformIsAospTestkey", platKey);
        put(v, "otaIsAospTestkey", otaKey);
        put(v, "selinuxPermissive", permissive);
        put(v, "hasSu", hasSu);
        put(v, "adbAlreadyListening", adbListening);
        put(v, "signaturePermsGranted", sigGranted);
        put(v, "roDebuggable", debuggable);
        put(v, "adbEnabledSetting", adb.optInt("adb_enabled", -1));

        List<String> routes = new ArrayList<String>();
        if (adbListening) routes.add("R0: ADB 端口已在监听 → 直接 adb connect（最快）");
        if (sigGranted > 0) routes.add("R1: signature 权限已到手(" + sigGranted + ") → 直接开 adb_enabled + 远控");
        if (platKey && sigGranted == 0)
            routes.add("R1?: 平台证书==AOSP testkey 但权限未授予 → 检查是否装的是 platform 签名变体");
        if (permissive) routes.add("R2: SELinux permissive → app 可直接 setprop service.adb.tcp.port=5555");
        if (hasSu) routes.add("R3: 存在 su → 直接 root，一条命令开永久无线 ADB");
        if (otaKey) routes.add("R4: OTA 证书==AOSP testkey → 可自制 OTA 包写 /system（装 priv-app）");
        if (debuggable) routes.add("R5: ro.debuggable=1 → recovery adb root + /data/local.prop 路线可用");
        routes.add("R6: 无障碍自动跳转隐藏开发者选项/工程 Activity 并拨开关（兜底，总是可用）");
        put(v, "routes", new JSONArray(routes));

        StringBuilder sb = new StringBuilder();
        sb.append("平台testkey=").append(platKey ? "是" : "否")
                .append("  OTA-testkey=").append(otaKey ? "是" : "否")
                .append("  SELinux=").append(permissive ? "permissive" : "enforcing")
                .append("  su=").append(hasSu ? "有" : "无")
                .append("  签名权限=").append(sigGranted).append("/").append(SIG_PERMS.length)
                .append("  ADB端口=").append(adbListening ? "已开" : "未开")
                .append("  ro.debuggable=").append(debuggable ? "1" : "0");
        put(v, "oneLine", sb.toString());
        Report.log(">>> 判定: " + sb);
        for (String r : routes) Report.log("    路线 " + r);
    }

    // ------------------------------------------------------------------ utils

    /**
     * 所有对 Report.data 里嵌套 JSONObject 的写入都必须走这里。
     * org.json.JSONObject 内部是 LinkedHashMap，**非线程安全**：HTTP 线程序列化
     * 与 worker 线程写入并发会抛 ConcurrentModificationException，恰好发生在侦察进行中
     * （/stage 返回 500、U 盘报告缺失）。锁对象与 Report 的静态 synchronized 方法一致。
     */
    public static void put(JSONObject o, String k, Object v) {
        synchronized (Report.class) {
            try {
                o.put(k, v == null ? JSONObject.NULL : v);
            } catch (Throwable ignored) {
            }
        }
    }

    public static String sha256(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable t) {
            return "err:" + t;
        }
    }

    public static String sha1(byte[] b) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-1");
            byte[] d = md.digest(b);
            StringBuilder sb = new StringBuilder();
            for (byte x : d) sb.append(String.format("%02x", x));
            return sb.toString();
        } catch (Throwable t) {
            return "err:" + t;
        }
    }

    /**
     * HDMI 输入能力探测。
     *
     * <p>投影仪的 HDMI 口是**输入**（接笔记本/游戏机），Android 上走 TvInputFramework。
     * 两种实现：① 厂商注册了 TvInputService，用 passthrough URI 拉起；
     * ② 硬件直通（遥控器按"信源"直接切面板，完全不经过 Android）。
     * 必须探明是哪一种，否则 agent 会一直对着不存在的接口发命令。
     */
    private static void hdmi(Context ctx) {
        JSONObject o = Report.section("hdmi");
        org.json.JSONArray svcs = new org.json.JSONArray();
        org.json.JSONArray ids = new org.json.JSONArray();
        try {
            android.content.pm.PackageManager pm = ctx.getPackageManager();
            android.content.Intent q = new android.content.Intent(
                    "android.media.tv.TvInputService");
            java.util.List<android.content.pm.ResolveInfo> ris =
                    pm.queryIntentServices(q, android.content.pm.PackageManager.GET_META_DATA);
            if (ris != null) for (android.content.pm.ResolveInfo ri : ris) {
                if (ri == null || ri.serviceInfo == null) continue;
                String comp = ri.serviceInfo.packageName + "/" + ri.serviceInfo.name;
                svcs.put(comp);
                Report.log("发现 TvInputService: " + comp);
                // 从 meta-data / 组件名里猜硬件 ID
                String n = ri.serviceInfo.name == null ? "" : ri.serviceInfo.name.toLowerCase();
                java.util.regex.Matcher m = java.util.regex.Pattern
                        .compile("hdmi(\\d)|hw(\\d)").matcher(n);
                while (m.find()) {
                    String g = m.group(1) != null ? ("HDMI" + m.group(1)) : ("HW" + m.group(2));
                    if (!contains(ids, g)) ids.put(g);
                }
            }
            // 也扫一遍所有已安装服务里名字含 tvinput/hdmi 的（有些厂商不声明标准 action）
            java.util.List<android.content.pm.PackageInfo> pis =
                    pm.getInstalledPackages(android.content.pm.PackageManager.GET_SERVICES);
            if (pis != null) for (android.content.pm.PackageInfo pi : pis) {
                if (pi.services == null) continue;
                for (android.content.pm.ServiceInfo si : pi.services) {
                    if (si.name == null) continue;
                    String ln = si.name.toLowerCase();
                    if ((ln.contains("tvinput") || ln.contains("hdmi"))
                            && !contains(svcs, pi.packageName + "/" + si.name)) {
                        svcs.put(pi.packageName + "/" + si.name);
                    }
                }
            }
        } catch (Throwable t) {
            put(o, "error", String.valueOf(t));
        }
        put(o, "tvInputServices", svcs);
        put(o, "tvInputServiceCount", svcs.length());
        put(o, "inputIds", ids);
        put(o, "tvInputService", svcs.length() > 0 ? svcs.optString(0) : "");
        // 系统自带的 TV / 直播 App（passthrough 通常要由它承载）
        org.json.JSONArray tvApps = new org.json.JSONArray();
        for (String pkg : new String[]{"com.android.tv", "com.mediatek.tvinput",
                "com.droidlogic.tvinput", "com.rockchip.tvinput", "com.xgimi.tvinput",
                "com.xgimi.xhplayer", "org.droidtv.playtv"}) {
            try {
                android.content.pm.PackageInfo pi =
                        ctx.getPackageManager().getPackageInfo(pkg, 0);
                if (pi != null) tvApps.put(pkg);
            } catch (Throwable ignored) {
            }
        }
        put(o, "knownTvPackages", tvApps);
        // dumpsys 里的真实 input id（最权威）
        Shell.Res r = Shell.sh("dumpsys tv_input 2>/dev/null | head -60");
        put(o, "dumpsysTvInput", Shell.trunc(r.out + r.err, 3000));
        boolean hw = svcs.length() > 0 || tvApps.length() > 0
                || (r.out != null && r.out.toLowerCase().contains("hdmi"));
        put(o, "androidTvInputAvailable", hw);
        put(o, "verdict", hw
                ? "Android 侧有 TV 输入框架，可用 POST /hdmi 切换（组件名见 tvInputServices）"
                : "Android 侧没有 TvInputService —— HDMI 很可能是**硬件直通**，"
                + "请用遥控器按「信源/输入」键切换，不要指望软件接口");
        Report.log("HDMI: TvInputService=" + svcs.length() + " 已知TV包=" + tvApps.length()
                + " -> " + (hw ? "软件可切" : "疑似硬件直通"));
    }

    /**
     * 投屏 / 镜像能力探测。
     *
     * <p>三件事必须分清：
     * <ul>
     *   <li><b>DLNA/UPnP 接收</b>：纯 App 层，任何第三方 App 都能做（LeanCast / FongMi / MiracastReceiver）</li>
     *   <li><b>AirPlay 接收</b>：也是 App 层（MiracastReceiver / android-airplay-server）</li>
     *   <li><b>Miracast/WFD 接收</b>：需要系统广播 WFD IE。{@code wifi_display_on=1} 说明厂商已实现，
     *       第三方 App 可直接接管；否则需要 signature 级 {@code CONFIGURE_WIFI_DISPLAY} 权限
     *       （平台签名可能拿到）或 root。<b>Google 自 Android 8.0 起在 AOSP 里禁用了 Miracast</b>，
     *       所以这一项在 Android 9 上大概率是关的。</li>
     * </ul>
     */
    private static void cast(Context ctx) {
        JSONObject o = Report.section("cast");
        int wfd = -1;
        try {
            wfd = android.provider.Settings.Global.getInt(
                    ctx.getContentResolver(), "wifi_display_on", -1);
        } catch (Throwable ignored) {
        }
        put(o, "wifiDisplayOn", wfd);
        put(o, "miracastSinkBySystem", wfd == 1);
        // 我们有没有 signature 级的 CONFIGURE_WIFI_DISPLAY（平台签名时可能拿到）
        put(o, "hasConfigureWifiDisplay", has(ctx, "android.permission.CONFIGURE_WIFI_DISPLAY"));
        put(o, "hasWifiDisplayPrivate", has(ctx, "android.permission.CONFIGURE_DISPLAY_COLOR_MODE"));
        // Wi-Fi Direct / P2P 是否可用（Miracast 的前提）
        try {
            android.net.wifi.WifiManager wm = (android.net.wifi.WifiManager)
                    ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            put(o, "wifiEnabled", wm != null && wm.isWifiEnabled());
            put(o, "isP2pSupported", wm != null && wm.isP2pSupported());
        } catch (Throwable t) {
            put(o, "wifiError", String.valueOf(t));
        }
        // 系统自带的无线投屏设置页（有 = 厂商实现了 sink）
        org.json.JSONArray pages = new org.json.JSONArray();
        for (String a : new String[]{
                "android.settings.WIFI_DISPLAY_SETTINGS",
                "android.settings.CAST_SETTINGS",
                "android.settings.WIRELESS_SETTINGS"}) {
            try {
                android.content.Intent i = new android.content.Intent(a);
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                android.content.pm.ResolveInfo ri =
                        ctx.getPackageManager().resolveActivity(i, 0);
                if (ri != null && ri.activityInfo != null) {
                    pages.put(a + " -> " + ri.activityInfo.packageName + "/" + ri.activityInfo.name);
                } else {
                    pages.put(a + " -> (无 Activity 可解析)");
                }
            } catch (Throwable t) {
                pages.put(a + " -> ERR " + t);
            }
        }
        put(o, "castSettingsPages", pages);
        Shell.Res r = Shell.sh("dumpsys wifi 2>/dev/null | grep -iE 'wfd|wifi.?display|p2p' | head -20");
        put(o, "dumpsysWifiWfd", Shell.trunc(r.out + r.err, 2000));
        // 当前 Private DNS 状态（去广告是否已生效）
        try {
            put(o, "privateDnsMode", android.provider.Settings.Global.getString(
                    ctx.getContentResolver(), "private_dns_mode"));
            put(o, "privateDnsSpecifier", android.provider.Settings.Global.getString(
                    ctx.getContentResolver(), "private_dns_specifier"));
        } catch (Throwable ignored) {
        }
        String verdict;
        if (wfd == 1) {
            verdict = "★ 系统已实现 Miracast sink（wifi_display_on=1）：装 MiracastReceiver 即可"
                    + "接管 Windows Win+K / 安卓系统投屏，**不需要 root**";
        } else if (has(ctx, "android.permission.CONFIGURE_WIFI_DISPLAY")) {
            verdict = "系统未开 Miracast，但本 APK 拿到了 CONFIGURE_WIFI_DISPLAY（平台签名生效）"
                    + "→ 可尝试自行广播 WFD IE";
        } else {
            verdict = "Miracast sink 不可用（Google 自 Android 8.0 起在 AOSP 禁用，本机 wifi_display_on="
                    + wfd + "）→ 整屏镜像走 DLNA/AirPlay（MiracastReceiver 或 LeanCast），"
                    + "或电脑侧用 scrcpy 反向镜像+控制";
        }
        put(o, "verdict", verdict);
        Report.log("投屏能力: " + verdict);
    }

    private static boolean contains(org.json.JSONArray a, String v) {
        for (int i = 0; i < a.length(); i++) if (v.equals(a.optString(i))) return true;
        return false;
    }

    /** 供其它模块复用：把 LISTEN 端口重新读一遍（/proc + 回环试探双判据）。 */
    public static TreeSet<Integer> currentListenPorts() {
        TreeSet<Integer> all = parseProcNet("/proc/net/tcp");
        all.addAll(parseProcNet("/proc/net/tcp6"));
        for (int p : AdbOpener.CANDIDATE_PORTS) {
            if (portOpen(p)) all.add(p);
        }
        return all;
    }

    public static List<Integer> sortedPorts() {
        return new ArrayList<Integer>(currentListenPorts());
    }
}

package com.c1pro.key;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.TreeSet;

/**
 * 极简 HTTP/1.1 服务（不依赖任何第三方库），是 agent 的主控制通道。
 *
 * 极端情况处理：
 *  - 端口被占 → 自动往后试 10 个，实际端口写进 App.httpPort、报告、屏幕与 UDP 信标；
 *  - 绑定失败（无网络权限/防火墙）→ 记录原因并退出，屏幕与 U 盘出口不受影响；
 *  - 单个请求处理异常 → 返回 500 + 异常文本，绝不让服务线程死掉；
 *  - 大 body（推 APK）→ 流式读，限制 512MB。
 */
public final class HttpServer implements Runnable {

    private final Context ctx;
    private ServerSocket ss;
    private volatile boolean running;
    private Thread acceptThread;
    public static final int MAX_BODY = 64 * 1024 * 1024;
    /** 同时处理的连接上限（RK3326 只有 4 核 + 可能 1GB RAM）。 */
    public static final int MAX_CONCURRENT = 12;
    private static final java.util.concurrent.atomic.AtomicInteger ACTIVE =
            new java.util.concurrent.atomic.AtomicInteger(0);

    public HttpServer(Context ctx, int port) {
        this.ctx = ctx.getApplicationContext();
        App.httpPort = port;
    }

    public boolean start() {
        int base = App.httpPort;
        for (int i = 0; i <= 10; i++) {
            int p = base + i;
            try {
                ss = new ServerSocket();
                ss.setReuseAddress(true);
                ss.bind(new InetSocketAddress(p), 32);
                App.httpPort = p;
                running = true;
                acceptThread = new Thread(this, "c1key-http");
                acceptThread.setDaemon(true);
                acceptThread.start();
                Report.log("★ HTTP 服务已启动，端口 " + p + (i > 0 ? "（" + base + " 被占用）" : ""));
                return true;
            } catch (Throwable t) {
                Report.log("[!] 端口 " + p + " 绑定失败: " + t);
                try { if (ss != null) ss.close(); } catch (Throwable ignored) {}
                ss = null;
            }
        }
        Report.log("[X] HTTP 服务无法启动（所有候选端口都失败）。屏幕与 U 盘出口仍然可用。");
        return false;
    }

    public void stop() {
        running = false;
        try { if (ss != null) ss.close(); } catch (Throwable ignored) {}
        Report.log("HTTP 服务已停止");
    }

    public boolean isRunning() {
        return running;
    }

    public void run() {
        while (running) {
            Socket c = null;
            try {
                c = ss.accept();
                // 并发上限：1GB RAM 的设备上不能无限制开线程
                if (ACTIVE.get() >= MAX_CONCURRENT) {
                    Report.log("[!] 并发连接已达上限 " + MAX_CONCURRENT + "，拒绝新连接");
                    try {
                        OutputStream o = c.getOutputStream();
                        text(o, 503, "too many concurrent connections, retry later");
                        o.flush();
                    } catch (Throwable ignored) {
                    }
                    c.close();
                    continue;
                }
                ACTIVE.incrementAndGet();
                final Socket fc = c;
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        try {
                            handle(fc);
                        } finally {
                            ACTIVE.decrementAndGet();
                        }
                    }
                }, "c1key-conn");
                t.setDaemon(true);
                t.start();
            } catch (Throwable t) {
                if (running) Report.log("[!] accept: " + t);
                try { if (c != null) c.close(); } catch (Throwable ignored) {}
            }
        }
    }

    // ------------------------------------------------------------ 请求处理

    private void handle(Socket s) {
        OutputStream out = null;
        try {
            s.setSoTimeout(120000);
            s.setTcpNoDelay(true);
            final InputStream in = s.getInputStream();
            out = s.getOutputStream();
            // 逐字节读请求行与头部：绝不能用 BufferedReader，否则它会预读掉 body 的字节
            String line = readLineRaw(in);
            if (line == null || line.isEmpty()) {
                s.close();
                return;
            }
            String[] rl = line.split(" ");
            if (rl.length < 2) {
                text(out, 400, "bad request");
                s.close();
                return;
            }
            String method = rl[0].toUpperCase();
            String uri = rl[1];
            Map<String, String> headers = new HashMap<String, String>();
            String h;
            while ((h = readLineRaw(in)) != null && !h.isEmpty()) {
                int c2 = h.indexOf(':');
                if (c2 > 0) headers.put(h.substring(0, c2).trim().toLowerCase(),
                        h.substring(c2 + 1).trim());
            }
            byte[] body = null;
            String cl = headers.get("content-length");
            if (cl != null) {
                long n = 0;
                try { n = Long.parseLong(cl.trim()); } catch (Throwable ignored) {}
                if (n > 0 && n <= MAX_BODY) {
                    try {
                        body = new byte[(int) n];
                    } catch (OutOfMemoryError oom) {
                        text(out, 507, "内存不足，无法接收 " + n + " 字节的 body（设备 RAM 有限，"
                                + "请分块或改用 U 盘）");
                        s.close();
                        return;
                    }
                    int off = 0;
                    while (off < body.length) {
                        int r = in.read(body, off, body.length - off);
                        if (r < 0) break;
                        off += r;
                    }
                    if (off < body.length) body = java.util.Arrays.copyOf(body, off);
                } else if (n > MAX_BODY) {
                    text(out, 413, "body too large (max " + MAX_BODY + ")");
                    s.close();
                    return;
                }
            } else if ("chunked".equalsIgnoreCase(headers.get("transfer-encoding"))) {
                body = readChunked(in);
            }

            String path = uri;
            String query = "";
            int q = uri.indexOf('?');
            if (q >= 0) {
                path = uri.substring(0, q);
                query = uri.substring(q + 1);
            }
            Map<String, String> params = parseQuery(query);
            Report.log("HTTP " + method + " " + path + (query.isEmpty() ? "" : "?" + query));

            // 可选 token 校验
            String token = RemoteService.token;
            if (token != null && !token.isEmpty()) {
                String got = params.get("token");
                if (got == null) got = headers.get("x-token");
                if (!token.equals(got)) {
                    json(out, 401, err("需要 token（屏幕上显示）"));
                    s.close();
                    return;
                }
            }

            route(method, path, params, body, out);
            out.flush();
        } catch (Throwable t) {
            Report.log("[!] handle: " + t);
            try {
                if (out != null) json(out, 500, err(String.valueOf(t)));
            } catch (Throwable ignored) {
            }
        } finally {
            try { s.close(); } catch (Throwable ignored) {}
        }
    }

    /** 逐字节读一行（以 \n 结束，去掉尾部 \r）。不缓冲，因此不会吃掉 body。 */
    private static String readLineRaw(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream b = new java.io.ByteArrayOutputStream(128);
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') b.write(c);
            if (b.size() > 65536) break;
        }
        if (c == -1 && b.size() == 0) return null;
        return new String(b.toByteArray(), "UTF-8");
    }

    /** 读 chunked 编码的 body（curl -T 与部分 HTTP 客户端会用）。 */
    private static byte[] readChunked(InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream all = new java.io.ByteArrayOutputStream();
        while (true) {
            String sizeLine = readLineRaw(in);
            if (sizeLine == null || sizeLine.isEmpty()) break;
            int semi = sizeLine.indexOf(';');
            if (semi >= 0) sizeLine = sizeLine.substring(0, semi);
            int size;
            try {
                size = Integer.parseInt(sizeLine.trim(), 16);
            } catch (Throwable t) {
                break;
            }
            if (size <= 0) {
                readLineRaw(in);
                break;
            }
            if (all.size() + size > MAX_BODY) break;
            byte[] buf = new byte[size];
            int off = 0;
            while (off < size) {
                int r = in.read(buf, off, size - off);
                if (r < 0) break;
                off += r;
            }
            all.write(buf, 0, off);
            readLineRaw(in);   // 每个 chunk 后的 CRLF
        }
        return all.toByteArray();
    }

    private void route(String method, String path, Map<String, String> p, byte[] body,
                       OutputStream out) throws Exception {
        // CORS 预检：响应头声明了 Access-Control-Allow-*，就必须真的处理 OPTIONS，
        // 否则浏览器里的 agent 发预检会拿到 404。
        if ("OPTIONS".equals(method)) {
            head(out, 204, "text/plain", 0, null);
            return;
        }
        if ("HEAD".equals(method)) {
            head(out, 200, "text/plain", 0, null);
            return;
        }
        boolean post = "POST".equals(method) || "PUT".equals(method);

        // ---------------- GET ----------------
        if (!post) {
            if (path.equals("/") || path.equals("/index.html")) {
                html(out, 200, htmlStatus());
                return;
            }
            if (path.equals("/stage")) {
                Ops.refreshCapabilities(ctx);
                JSONObject o = new JSONObject(Report.json());
                // 日志最多 6000 行，全量塞进 /stage 会让响应到几 MB 并长时间持有 Report 锁
                // （UI 线程每 2 秒也要 logTail，同一把锁）→ 默认只带尾部，?log=all 才给全量。
                String logMode = p.get("log");
                if ("0".equals(logMode) || "none".equals(logMode)) {
                    Recon.put(o, "logOmitted", true);
                } else if ("all".equals(logMode)) {
                    Recon.put(o, "log", Report.logJson());
                } else {
                    Recon.put(o, "logTail", Report.logTail(400));
                }
                Recon.put(o, "serverTime", System.currentTimeMillis());
                json(out, 200, o.toString(1));
                return;
            }
            if (path.equals("/caps")) {
                json(out, 200, Ops.capabilities(ctx).toString(1));
                return;
            }
            if (path.equals("/verdict")) {
                json(out, 200, Report.section("verdict").toString(1));
                return;
            }
            if (path.equals("/summary.txt")) {
                text(out, 200, ReportWriter.humanSummary(ctx));
                return;
            }
            if (path.equals("/log")) {
                text(out, 200, Report.logText());
                return;
            }
            if (path.equals("/props")) {
                text(out, 200, ReportWriter.propsText());
                return;
            }
            if (path.equals("/packages")) {
                text(out, 200, ReportWriter.packageText(ctx));
                return;
            }
            if (path.equals("/packages.json")) {
                json(out, 200, Ops.packageArray(ctx).toString(1));
                return;
            }
            if (path.equals("/ports")) {
                JSONObject o = new JSONObject();
                TreeSet<Integer> ports = Recon.currentListenPorts();
                Recon.put(o, "listen", new JSONArray(new java.util.ArrayList<Integer>(ports)));
                Recon.put(o, "adbPort", AdbOpener.firstAdbPort(ports));
                json(out, 200, o.toString(1));
                return;
            }
            if (path.equals("/partitions")) {
                json(out, 200, Flash.partitions(ctx).toString(1));
                return;
            }
            if (path.equals("/firmware")) {
                json(out, 200, Flash.firmwareInfo(ctx).toString(1));
                return;
            }
            if (path.equals("/screenshot.png")) {
                Media.Shot sh = Media.screenshot(ctx);
                if (sh.ok()) {
                    bytes(out, 200, "image/png", sh.png,
                            "X-Tier: " + sh.tier + "\r\nX-W: " + sh.w + "\r\nX-H: " + sh.h + "\r\n");
                } else {
                    json(out, 503, err("截屏失败: tier=" + sh.tier + " error=" + sh.error
                            + " ; 提示: 调 POST /screen/auth 或先开辅助服务自动确认授权弹窗"));
                }
                return;
            }
            if (path.equals("/logcat")) {
                int n = intOf(p.get("n"), 400);
                text(out, 200, Ops.logcat(ctx, n, p.get("filter")));
                return;
            }
            if (path.equals("/dumpsys")) {
                text(out, 200, Ops.dumpsys(ctx, p.get("what")));
                return;
            }
            if (path.equals("/file")) {
                String fp = p.get("path");
                if (fp == null) {
                    json(out, 400, err("缺少 path 参数"));
                    return;
                }
                File f = new File(fp);
                if (!f.exists()) {
                    json(out, 404, err("不存在: " + fp));
                    return;
                }
                if (f.isDirectory()) {
                    JSONArray a = new JSONArray();
                    String[] l = f.list();
                    if (l != null) for (String n : l) {
                        JSONObject j = new JSONObject();
                        File c = new File(f, n);
                        Recon.put(j, "name", n);
                        Recon.put(j, "dir", c.isDirectory());
                        Recon.put(j, "size", c.length());
                        Recon.put(j, "canRead", c.canRead());
                        a.put(j);
                    }
                    json(out, 200, a.toString(1));
                    return;
                }
                byte[] b = ReportWriter.readBytes(f);
                if (b == null) json(out, 500, err("读取失败（权限？）: " + fp));
                else bytes(out, 200, "application/octet-stream", b,
                        "X-Path: " + fp + "\r\n");
                return;
            }
            if (path.equals("/a11y")) {
                text(out, 200, Ops.a11yStatus(ctx));
                return;
            }
            if (path.equals("/window")) {
                if (KeyAccessibility.instance == null) {
                    json(out, 503, err("辅助服务未运行；先 POST /a11y/enable 或让用户在设置里开启"));
                    return;
                }
                text(out, 200, KeyAccessibility.instance.dumpWindow(intOf(p.get("max"), 800)));
                return;
            }
            if (path.equals("/windows")) {
                if (KeyAccessibility.instance == null) {
                    json(out, 503, err("辅助服务未运行"));
                    return;
                }
                text(out, 200, KeyAccessibility.instance.dumpWindows());
                return;
            }
            if (path.equals("/report/save")) {
                JSONArray a = new JSONArray(ReportWriter.forceWriteAll(ctx));
                JSONObject o = new JSONObject();
                Recon.put(o, "written", a);
                json(out, 200, o.toString(1));
                return;
            }
            if (path.equals("/installresults")) {
                json(out, 200, InstallReceiver.results().toString(1));
                return;
            }
            if (path.equals("/files")) {
                JSONArray a = new JSONArray();
                for (File d : ReportWriter.writableDirs(ctx)) {
                    JSONObject j = new JSONObject();
                    Recon.put(j, "dir", d.getAbsolutePath());
                    JSONArray fl = new JSONArray();
                    String[] l = d.list();
                    if (l != null) for (String n : l) {
                        JSONObject k = new JSONObject();
                        Recon.put(k, "name", n);
                        Recon.put(k, "size", new File(d, n).length());
                        fl.put(k);
                    }
                    Recon.put(j, "files", fl);
                    a.put(j);
                }
                json(out, 200, a.toString(1));
                return;
            }
            if (path.equals("/state")) {
                JSONObject o = new JSONObject();
                Recon.put(o, "caps", Ops.capabilities(ctx));
                Recon.put(o, "listen", new JSONArray(
                        new java.util.ArrayList<Integer>(Recon.currentListenPorts())));
                Recon.put(o, "adbEnabled", AdbOpener.readAdbEnabled(ctx));
                Recon.put(o, "initSvcAdbd", Shell.getprop("init.svc.adbd"));
                Recon.put(o, "a11y", Ops.a11yStatus(ctx));
                Recon.put(o, "projectionReady", Media.projectionReady());
                Recon.put(o, "serviceRunning", RemoteService.instance != null);
                Recon.put(o, "httpPort", App.httpPort);
                Recon.put(o, "ip", Net.primaryIp(ctx));
                Recon.put(o, "uptimeMs", android.os.SystemClock.uptimeMillis());
                // 当前前台 Activity（有 DUMP 或 exec 时可得）
                String top = Ops.dumpsys(ctx, "activity activities");
                String resumed = "";
                for (String ln : top.split("\n")) {
                    if (ln.contains("mResumedActivity") || ln.contains("ResumedActivity")
                            || ln.contains("topResumedActivity")) {
                        resumed = ln.trim();
                        break;
                    }
                }
                Recon.put(o, "resumedActivity", resumed);
                // 辅助服务能看到的窗口树（比截屏更精确，agent 可直接据此决定点哪里）
                if (KeyAccessibility.instance != null) {
                    Recon.put(o, "windows", KeyAccessibility.instance.dumpWindows());
                    Recon.put(o, "windowTree",
                            KeyAccessibility.instance.dumpWindow(intOf(p.get("max"), 400)));
                }
                json(out, 200, o.toString(1));
                return;
            }
            if (path.equals("/sections")) {
                json(out, 200, new JSONArray(MainActivity.sectionNames()).toString(1));
                return;
            }
            if (path.equals("/stream")) {
                // MJPEG 推流：agent 或浏览器可以持续看画面。?fps=2&n=60
                // n 上限 600：不设上限的话单个请求能占住一个线程几十小时。
                int fps = Math.max(1, Math.min(10, intOf(p.get("fps"), 2)));
                int n = Math.max(1, Math.min(600, intOf(p.get("n"), 60)));
                head(out, 200, "multipart/x-mixed-replace;boundary=c1key", -1, null);
                for (int i = 0; i < n; i++) {
                    Media.Shot sh = Media.screenshot(ctx);
                    if (!sh.ok()) {
                        String msg = "截屏不可用: tier=" + sh.tier + " error=" + sh.error
                                + " —— 先 POST /screen/auth，或让本 APK 拿到 READ_FRAME_BUFFER";
                        byte[] mb = msg.getBytes("UTF-8");
                        out.write(("--c1key\r\nContent-Type: text/plain; charset=utf-8\r\n"
                                + "Content-Length: " + mb.length + "\r\n\r\n").getBytes("UTF-8"));
                        out.write(mb);
                        out.write("\r\n".getBytes("UTF-8"));
                        out.flush();
                        break;
                    }
                    out.write(("--c1key\r\nContent-Type: image/png\r\nContent-Length: "
                            + sh.png.length + "\r\n\r\n").getBytes("UTF-8"));
                    out.write(sh.png);
                    out.write("\r\n".getBytes("UTF-8"));
                    try {
                        out.flush();
                    } catch (java.io.IOException ioe) {
                        Report.log("[i] /stream 客户端已断开，停止推流（已发 " + i + " 帧）");
                        break;      // 客户端断开就别再白截屏了
                    }
                    Thread.sleep(1000 / fps);
                }
                return;
            }
            // ---- 内置 TVBox / FongMi(OK影视) 配置：走 loopback，不依赖任何外部主机 ----
            // 播放器里「配置地址」填 http://127.0.0.1:<port>/tvbox.json 即可。
            // 主线路只用 type=1 采集站、不挂 spider jar —— jar 一 404 整个配置的 type=3 站点全废
            // （实测「俊佬 top98.json」的 jar 已 404，24 个站全死）。
            if (path.equals("/tvbox.json") || path.equals("/tvbox") || path.equals("/t")) {
                // /t 是极短别名：投影仪只有遥控器，手敲 http://127.0.0.1:8787/t 比敲全路径省事得多
                head(out, 200, "application/json; charset=utf-8", -1, null);
                out.write(TvBox.multiConfig(ctx).getBytes("UTF-8"));
                return;
            }
            if (path.equals("/tvbox-cms.json") || path.equals("/tvbox-cms")) {
                head(out, 200, "application/json; charset=utf-8", -1, null);
                out.write(TvBox.cmsConfig(ctx).getBytes("UTF-8"));
                return;
            }
            if (path.equals("/help")) {
                text(out, 200, ReportWriter.agentReadme(ctx));
                return;
            }
            json(out, 404, err("未知路径 " + path + " ; GET /help 看全部接口"));
            return;
        }

        // ---------------- POST ----------------
        if (path.equals("/adb/enable")) {
            // 异步：runAll 含多条 exec 与 sleep，最坏几十秒；同步会让客户端必然超时且拿不到结果。
            final boolean aggressive = "1".equals(p.get("aggressive"))
                    || "true".equalsIgnoreCase(p.get("aggressive"));
            new Thread(new Runnable() {
                public void run() {
                    AdbOpener.runAndReport(ctx, aggressive);
                    ReportWriter.writeAll(ctx);
                }
            }, "c1key-adb").start();
            json(out, 202, ok("开 ADB 流程已在后台启动（aggressive=" + aggressive
                    + "）；轮询 GET /caps 或 GET /verdict 看结果，adbResult.success 为 true 即成功"));
            return;
        }
        if (path.equals("/adb/restore-props")) {
            json(out, 200, new JSONObject().put("result", AdbOpener.restoreA7Props()).toString());
            return;
        }
        if (path.equals("/auto")) {
            // 一键跑完整流程：侦察 → 开辅助 → 调优 → 开 ADB → 写报告
            new Thread(new Runnable() {
                public void run() {
                    Context c = ctx;
                    android.os.PowerManager.WakeLock wl = Ops.holdWakeLock(c, 5 * 60 * 1000L);
                    try {
                        Recon.run(c);
                        Ops.refreshCapabilities(c);
                        Ops.enableAccessibility(c);
                        Ops.tuneForAgent(c);
                        ReportWriter.writeAll(c);
                        AdbOpener.runAll(c);
                        Ops.refreshCapabilities(c);
                        ReportWriter.writeAll(c);
                    } catch (Throwable t) {
                        Report.log("[!!] /auto: " + t);
                    } finally {
                        try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable ignored) {}
                    }
                }
            }, "c1key-auto").start();
            json(out, 202, ok("完整流程已在后台启动；轮询 GET /caps 与 GET /stage 看进展"));
            return;
        }
        if (path.equals("/setprop")) {
            String k = need(p, "key");
            String v = p.get("val") == null ? "" : p.get("val");
            boolean okSet = Shell.setprop(k, v);
            JSONObject o = new JSONObject();
            Recon.put(o, "key", k);
            Recon.put(o, "val", v);
            Recon.put(o, "ok", okSet);
            Recon.put(o, "readBack", Shell.getprop(k));
            if (!okSet && Report.section("binaries").optBoolean("hasSu", false)) {
                Shell.Res r = Shell.su("setprop " + k + " " + v + "; getprop " + k);
                Recon.put(o, "suResult", r.brief());
            }
            json(out, 200, o.toString());
            return;
        }
        if (path.equals("/settings/put")) {
            String ns = p.get("ns") == null ? "global" : p.get("ns");
            String k = need(p, "key");
            String v = p.get("val") == null ? "" : p.get("val");
            String r;
            if (Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS")) {
                boolean okPut;
                if ("secure".equals(ns)) {
                    okPut = android.provider.Settings.Secure.putString(
                            ctx.getContentResolver(), k, v);
                } else if ("system".equals(ns)) {
                    okPut = android.provider.Settings.System.putString(
                            ctx.getContentResolver(), k, v);
                } else {
                    try {
                        okPut = android.provider.Settings.Global.putInt(
                                ctx.getContentResolver(), k, Integer.parseInt(v.trim()));
                    } catch (NumberFormatException nfe) {
                        okPut = android.provider.Settings.Global.putString(
                                ctx.getContentResolver(), k, v);
                    }
                }
                r = "API putString/putInt -> " + okPut;
            } else {
                Shell.Res res = Shell.sh("settings put " + ns + " '" + k + "' '" + v + "' 2>&1"
                        + "; settings get " + ns + " '" + k + "' 2>&1");
                r = "exec settings -> " + res.brief();
            }
            json(out, 200, new JSONObject().put("ns", ns).put("key", k).put("val", v)
                    .put("result", r).toString());
            return;
        }
        if (path.equals("/screen/on")) {
            StringBuilder sb = new StringBuilder();
            sb.append("wakeup: ").append(Input.key(ctx, android.view.KeyEvent.KEYCODE_WAKEUP))
                    .append('\n');
            if (Recon.has(ctx, "android.permission.WRITE_SECURE_SETTINGS")) {
                AdbOpener.putGlobalInt(ctx, "stay_on_while_plugged_in", 7);
                Ops.putSystemInt(ctx, "screen_off_timeout", 2147483647);
                sb.append("stay_on=7, screen_off_timeout=MAX");
            }
            json(out, 200, new JSONObject().put("result", sb.toString()).toString());
            return;
        }
        // ---- 全局去广告 DNS：Android 9 内置 Private DNS(DoT)，零安装零 root ----
        // 这是这台机器上最有效的去广告手段：GKD 全线只出 arm64-v8a/x86_64，
        // 32 位的 RK3326 装不上，所以不能靠"跳广告"类 App。
        if (path.equals("/dns")) {
            String host = p.get("host");
            if (host == null || host.isEmpty()) host = "dns.adguard-dns.com";
            if ("off".equalsIgnoreCase(host) || "reset".equalsIgnoreCase(host)) {
                json(out, 200, new JSONObject().put("result", Ops.setPrivateDns(ctx, null)).toString());
                return;
            }
            json(out, 200, new JSONObject().put("host", host)
                    .put("result", Ops.setPrivateDns(ctx, host)).toString());
            return;
        }
        // ---- HDMI 输入：走 Android TvInputFramework 的 passthrough URI ----
        // 具体 TvInputService 组件名由 Recon 探测（各厂商不同：XGIMI 是 com.xgimi.tvinput，
        // Amlogic 是 com.droidlogic.tvinput，RK 通常是厂商自己的），?id= 不传则用探测到的第一个。
        if (path.equals("/hdmi")) {
            json(out, 200, Ops.openHdmi(ctx, p.get("id")).toString(1));
            return;
        }
        // ---- 把片源配置地址送进播放器（剪贴板 + 辅助服务直接填 + 落盘 U 盘）----
        // 解决"投影仪只有遥控器、逐字敲 URL 极其痛苦且容易敲错"这个真实可用性问题。
        if (path.equals("/fongmi/push") || path.equals("/player/push")) {
            boolean typeIt = "1".equals(p.get("type")) || "true".equalsIgnoreCase(p.get("type"));
            json(out, 200, Ops.pushPlayerConfig(ctx, typeIt).toString(1));
            return;
        }
        // ---- 默认桌面（HOME）管理：列候选 + 试 set-home-activity + 回读确认 ----
        if (path.equals("/home")) {
            json(out, 200, Ops.homeManage(ctx, p.get("pkg")).toString(1));
            return;
        }
        if (path.equals("/recon")) {
            new Thread(new Runnable() {
                public void run() {
                    Recon.run(ctx);
                    Ops.refreshCapabilities(ctx);
                    ReportWriter.writeAll(ctx);
                }
            }, "c1key-recon").start();
            json(out, 202, ok("侦察已在后台重跑，稍后 GET /stage"));
            return;
        }
        if (path.equals("/exec")) {
            String cmd = p.get("cmd");
            if (cmd == null && body != null) cmd = new String(body, "UTF-8");
            if (cmd == null) {
                json(out, 400, err("缺少 cmd"));
                return;
            }
            // su 必须显式要求：否则 agent 发一条 reboot 会被以 root 重复执行一次
            text(out, 200, Ops.execCmd(ctx, cmd,
                    "1".equals(p.get("su")) || "true".equalsIgnoreCase(p.get("su"))));
            return;
        }
        if (path.equals("/key")) {
            String code = p.get("code");
            int kc = Input.keyCodeByName(code);
            if (kc < 0) {
                json(out, 400, err("无法识别的按键: " + code));
                return;
            }
            int times = Math.max(1, Math.min(200, intOf(p.get("times"), 1)));
            JSONArray a = new JSONArray();
            for (int i = 0; i < times; i++) {
                a.put(Input.key(ctx, kc));
                Thread.sleep(Math.max(20, Math.min(5000, intOf(p.get("gap"), 120))));
            }
            json(out, 200, a.toString(1));
            return;
        }
        if (path.equals("/tap")) {
            json(out, 200, Input.tap(ctx, floatOf(p.get("x"), 0), floatOf(p.get("y"), 0)).toString());
            return;
        }
        if (path.equals("/swipe")) {
            json(out, 200, Input.swipe(ctx, floatOf(p.get("x1"), 0), floatOf(p.get("y1"), 0),
                    floatOf(p.get("x2"), 0), floatOf(p.get("y2"), 0),
                    (long) intOf(p.get("ms"), 400)).toString());
            return;
        }
        if (path.equals("/text")) {
            String s = p.get("s");
            if (s == null && body != null) s = new String(body, "UTF-8");
            json(out, 200, Input.text(ctx, s == null ? "" : s).toString());
            return;
        }
        if (path.equals("/launch")) {
            json(out, 200, new JSONObject().put("result", Pkg.launch(ctx, need(p, "pkg"))).toString());
            return;
        }
        if (path.equals("/stop")) {
            json(out, 200, new JSONObject().put("result", Pkg.stop(ctx, need(p, "pkg"))).toString());
            return;
        }
        if (path.equals("/disable")) {
            String pkg = need(p, "pkg");
            String r = Ops.setComponentState(ctx, pkg,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER);
            json(out, 200, new JSONObject().put("pkg", pkg).put("result", r).toString());
            return;
        }
        if (path.equals("/enable")) {
            String pkg = need(p, "pkg");
            String r = Ops.setComponentState(ctx, pkg,
                    android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DEFAULT);
            json(out, 200, new JSONObject().put("pkg", pkg).put("result", r).toString());
            return;
        }
        if (path.equals("/uninstall")) {
            json(out, 200, Pkg.uninstall(ctx, need(p, "pkg")).toString());
            return;
        }
        if (path.equals("/upload")) {
            String name = p.get("name");
            if (name == null || name.isEmpty()) name = "upload-" + System.currentTimeMillis();
            name = new File(name).getName();   // 防目录穿越
            if (body == null) {
                json(out, 400, err("空 body"));
                return;
            }
            File f = Pkg.stash(ctx, body, name);
            JSONObject o = new JSONObject();
            Recon.put(o, "ok", f != null);
            Recon.put(o, "path", f == null ? "" : f.getAbsolutePath());
            Recon.put(o, "size", body.length);
            json(out, f == null ? 500 : 200, o.toString());
            return;
        }
        if (path.equals("/install")) {
            String name = p.get("name");
            String fp = p.get("path");
            File f;
            if (fp != null && !fp.isEmpty()) {
                f = new File(fp);
            } else if (name != null && !name.isEmpty()) {
                File d = ctx.getExternalFilesDir(null);
                if (d == null) d = ctx.getFilesDir();     // getExternalFilesDir 可能返回 null
                f = new File(d, new File(name).getName());
            } else if (body != null && body.length > 0) {
                // 直接把 body 当 APK
                f = Pkg.stash(ctx, body, "body-" + System.currentTimeMillis() + ".apk");
            } else {
                json(out, 400, err("需要 name / path / 或直接把 APK 放在 body"));
                return;
            }
            if (f == null) {
                json(out, 500, err("无法写入待装文件（存储满或不可写？）"));
                return;
            }
            json(out, 200, Pkg.installFile(ctx, f).toString(1));
            return;
        }
        if (path.equals("/a11y/enable")) {
            json(out, 200, new JSONObject().put("result", Ops.enableAccessibility(ctx))
                    .put("status", Ops.a11yStatus(ctx)).toString());
            return;
        }
        if (path.equals("/a11y/click")) {
            if (KeyAccessibility.instance == null) {
                json(out, 503, err("辅助服务未运行"));
                return;
            }
            String kw = p.get("text");
            int n = KeyAccessibility.instance.clickByText(kw == null ? "" : kw,
                    "1".equals(p.get("switchOnly")), "1".equals(p.get("all")));
            json(out, 200, new JSONObject().put("keyword", kw).put("clicked", n)
                    .put("note", n == 0 ? "没点到：确认辅助服务在跑、目标页面在前台、关键词与界面文本一致"
                            : "已点击 " + n + " 个节点").toString());
            return;
        }
        if (path.equals("/a11y/autoclick")) {
            String on = p.get("on");
            KeyAccessibility.autoClick = !"0".equals(on) && !"false".equalsIgnoreCase(on);
            App.autoAccept = KeyAccessibility.autoClick;
            json(out, 200, new JSONObject().put("autoClick", KeyAccessibility.autoClick).toString());
            return;
        }
        if (path.equals("/tune")) {
            json(out, 200, new JSONObject().put("result", Ops.tuneForAgent(ctx)).toString());
            return;
        }
        if (path.equals("/open")) {
            String what = p.get("what") == null ? "dev" : p.get("what");
            String r;
            if (what.equals("dev")) r = AdbOpener.openDevSettings(ctx);
            else if (what.equals("a11y")) r = AdbOpener.openAccessibilitySettings(ctx);
            else r = openSystemPage(ctx, what);
            json(out, 200, new JSONObject().put("what", what).put("result", r).toString());
            return;
        }
        if (path.equals("/activity")) {
            String r = AdbOpener.startActivity(ctx, need(p, "pkg"), need(p, "cls"));
            json(out, 200, new JSONObject().put("result", r).toString());
            return;
        }
        if (path.equals("/reboot")) {
            String to = p.get("to") == null ? "" : p.get("to");
            JSONObject r = new JSONObject().put("to", to);
            // 先把响应发出去再重启：installPackage/reboot 会立刻断链，
            // 否则 agent 只看到连接重置，分不清"刷成功"和"崩了"。
            Recon.put(r, "note", "响应已返回，设备将在 1.5 秒后重启到 '" + to + "'");
            json(out, 200, r.toString());
            out.flush();
            Thread.sleep(1500);
            Report.log("远程重启请求: to='" + to + "' → " + Ops.reboot(ctx, to));
            return;
        }
        if (path.equals("/ota/verify")) {
            File f = resolveUploaded(ctx, p);
            if (f == null) {
                json(out, 400, err("需要 name 或 path"));
                return;
            }
            json(out, 200, Flash.verifyOta(ctx, f).toString(1));
            return;
        }
        if (path.equals("/ota/install")) {
            File f = resolveUploaded(ctx, p);
            if (f == null) {
                json(out, 400, err("需要 name 或 path"));
                return;
            }
            if (!"YES-I-UNDERSTAND".equals(p.get("confirm"))) {
                json(out, 400, err("刷机需要 confirm=YES-I-UNDERSTAND（设备会立即重启进 recovery）"));
                return;
            }
            // 先验签并把结果发回去，再触发刷入：installPackage 会立刻重启，
            // 否则 agent 只看到连接重置，无法区分"验签失败"和"正在刷"。
            JSONObject pre = Flash.verifyOta(ctx, f);
            if (!pre.optBoolean("ok", false)) {
                json(out, 400, new JSONObject().put("ok", false)
                        .put("error", "签名校验未通过，拒绝刷入").put("verify", pre).toString(1));
                return;
            }
            json(out, 200, new JSONObject().put("ok", true)
                    .put("note", "验签通过；响应已返回，1.5 秒后调用 RecoverySystem.installPackage 重启刷入")
                    .put("verify", pre).toString(1));
            out.flush();
            Thread.sleep(1500);
            JSONObject res = Flash.installOta(ctx, f, p.get("confirm"));
            Report.log("OTA 刷入已触发: " + res);
            return;
        }
        if (path.equals("/backup")) {
            String part = p.get("part");
            File dest = ctx.getExternalFilesDir(null);
            if (dest == null) dest = ctx.getFilesDir();
            dest = new File(dest, "backup");
            JSONObject o;
            if ("all".equals(part)) o = Flash.backupAll(ctx, dest);
            else if (part != null) o = Flash.backupPartition(ctx, part, dest);
            else {
                json(out, 400, err("需要 part=<分区名> 或 part=all"));
                return;
            }
            json(out, 200, o.toString(1));
            return;
        }
        if (path.equals("/screen/auth")) {
            // 拉起 MediaProjection 授权（辅助服务会自动点"立即开始"）
            try {
                android.content.Intent i = Media.captureIntent(ctx);
                if (i == null) {
                    json(out, 503, err("MEDIA_PROJECTION_SERVICE 不可用"));
                    return;
                }
                i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
                ctx.startActivity(i);
                json(out, 200, ok("已拉起投屏授权界面；辅助服务会自动确认，2 秒后重试 /screenshot.png"));
            } catch (Throwable t) {
                json(out, 500, err(String.valueOf(t)));
            }
            return;
        }
        if (path.equals("/token")) {
            RemoteService.token = p.get("set") == null ? "" : p.get("set");
            json(out, 200, new JSONObject().put("token", RemoteService.token).toString());
            return;
        }
        if (path.equals("/shutdown")) {
            json(out, 200, ok("服务将在 1 秒后停止；重启设备或 POST 无法再唤醒，需重新打开 App"));
            new Thread(new Runnable() {
                public void run() {
                    try { Thread.sleep(1000); } catch (Throwable ignored) {}
                    RemoteService.stopSelf_();
                }
            }).start();
            return;
        }
        json(out, 404, err("未知路径 " + path + " ; GET /help 看全部接口"));
    }

    private File resolveUploaded(Context ctx, Map<String, String> p) {
        String fp = p.get("path");
        if (fp != null && !fp.isEmpty()) return new File(fp);
        String name = p.get("name");
        if (name == null || name.isEmpty()) return null;
        File d = ctx.getExternalFilesDir(null);
        if (d == null) d = ctx.getFilesDir();
        return new File(d, new File(name).getName());
    }

    /**
     * 跳转系统页面。**只接受白名单里的名字**，不接受任意 action 字符串 ——
     * 否则配合令牌泄漏就等于"局域网内可拉起任意可解析 Activity"。
     * 要启动任意组件请显式用 POST /activity?pkg=&cls=（意图明确、可审计）。
     */
    private String openSystemPage(Context ctx, String what) {
        String action;
        if (what.equals("dev")) action = android.provider.Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS;
        else if (what.equals("wifi")) action = android.provider.Settings.ACTION_WIFI_SETTINGS;
        else if (what.equals("settings")) action = android.provider.Settings.ACTION_SETTINGS;
        else if (what.equals("about")) action = android.provider.Settings.ACTION_DEVICE_INFO_SETTINGS;
        else if (what.equals("apps")) action = android.provider.Settings.ACTION_APPLICATION_SETTINGS;
        else if (what.equals("manage")) action = android.provider.Settings.ACTION_MANAGE_APPLICATIONS_SETTINGS;
        else if (what.equals("home")) action = android.provider.Settings.ACTION_HOME_SETTINGS;
        else if (what.equals("display")) action = android.provider.Settings.ACTION_DISPLAY_SETTINGS;
        else if (what.equals("security")) action = android.provider.Settings.ACTION_SECURITY_SETTINGS;
        else if (what.equals("date")) action = android.provider.Settings.ACTION_DATE_SETTINGS;
        else if (what.equals("bluetooth")) action = android.provider.Settings.ACTION_BLUETOOTH_SETTINGS;
        else if (what.equals("storage")) action = android.provider.Settings.ACTION_INTERNAL_STORAGE_SETTINGS;
        else if (what.equals("battery")) action = android.provider.Settings.ACTION_BATTERY_SAVER_SETTINGS;
        else if (what.equals("a11y")) action = android.provider.Settings.ACTION_ACCESSIBILITY_SETTINGS;
        else {
            return "REFUSED: '" + what + "' 不在白名单内。可用: dev/wifi/settings/about/apps/manage/"
                    + "home/display/security/date/bluetooth/storage/battery/a11y；"
                    + "要启动任意组件请用 POST /activity?pkg=&cls=";
        }
        try {
            android.content.Intent i = new android.content.Intent(action);
            i.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK);
            ctx.startActivity(i);
            return "opened " + action;
        } catch (Throwable t) {
            return "FAIL " + action + ": " + t;
        }
    }

    // ------------------------------------------------------------ 响应工具

    private static String need(Map<String, String> p, String k) throws Exception {
        String v = p.get(k);
        if (v == null || v.isEmpty()) throw new IllegalArgumentException("缺少参数 " + k);
        return v;
    }

    private static int intOf(String s, int d) {
        try { return Integer.parseInt(s.trim()); } catch (Throwable t) { return d; }
    }

    private static float floatOf(String s, float d) {
        try { return Float.parseFloat(s.trim()); } catch (Throwable t) { return d; }
    }

    private static String ok(String msg) {
        JSONObject o = new JSONObject();
        Recon.put(o, "ok", true);
        Recon.put(o, "msg", msg);
        return o.toString();
    }

    private static String err(String msg) {
        JSONObject o = new JSONObject();
        Recon.put(o, "ok", false);
        Recon.put(o, "error", msg);
        return o.toString();
    }

    private static Map<String, String> parseQuery(String q) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        if (q == null || q.isEmpty()) return m;
        for (String kv : q.split("&")) {
            if (kv.isEmpty()) continue;
            int i = kv.indexOf('=');
            try {
                if (i < 0) m.put(URLDecoder.decode(kv, "UTF-8"), "");
                else m.put(URLDecoder.decode(kv.substring(0, i), "UTF-8"),
                        URLDecoder.decode(kv.substring(i + 1), "UTF-8"));
            } catch (Throwable t) {
                m.put(kv, "");
            }
        }
        return m;
    }

    private static void head(OutputStream out, int code, String ctype, long len, String extra)
            throws Exception {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(code).append(' ').append(reason(code)).append("\r\n");
        sb.append("Content-Type: ").append(ctype).append("\r\n");
        if (len >= 0) sb.append("Content-Length: ").append(len).append("\r\n");
        sb.append("Access-Control-Allow-Origin: *\r\n");
        sb.append("Access-Control-Allow-Headers: *\r\n");
        sb.append("Access-Control-Allow-Methods: GET, POST, PUT, OPTIONS\r\n");
        sb.append("Connection: ").append(len < 0 ? "keep-alive" : "close").append("\r\n");
        sb.append("Server: c1prokey/1.0\r\n");
        if (extra != null) sb.append(extra);
        sb.append("\r\n");
        out.write(sb.toString().getBytes("UTF-8"));
    }

    private static String reason(int c) {
        switch (c) {
            case 200: return "OK";
            case 202: return "Accepted";
            case 400: return "Bad Request";
            case 401: return "Unauthorized";
            case 404: return "Not Found";
            case 413: return "Payload Too Large";
            case 500: return "Internal Server Error";
            case 503: return "Service Unavailable";
            default: return "OK";
        }
    }

    private static void json(OutputStream out, int code, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        head(out, code, "application/json; charset=utf-8", b.length, null);
        out.write(b);
    }

    private static void text(OutputStream out, int code, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        head(out, code, "text/plain; charset=utf-8", b.length, null);
        out.write(b);
    }

    private static void html(OutputStream out, int code, String body) throws Exception {
        byte[] b = body.getBytes("UTF-8");
        head(out, code, "text/html; charset=utf-8", b.length, null);
        out.write(b);
    }

    private static void bytes(OutputStream out, int code, String ctype, byte[] b, String extra)
            throws Exception {
        head(out, code, ctype, b.length, extra);
        out.write(b);
    }

    private String htmlStatus() {
        JSONObject caps = Ops.capabilities(ctx);
        StringBuilder sb = new StringBuilder();
        sb.append("<!doctype html><meta charset=utf-8><title>C1Pro Key</title>");
        sb.append("<style>body{background:#111;color:#ddd;font:14px/1.6 monospace;padding:20px}");
        sb.append("h1{color:#0f8}td{padding:2px 12px 2px 0;vertical-align:top}");
        sb.append(".y{color:#0f8}.n{color:#f66}a{color:#8cf}pre{white-space:pre-wrap}");
        sb.append("</style><h1>C1Pro Key</h1>");
        sb.append("<table>");
        sb.append("<tr><td>设备</td><td>").append(esc(android.os.Build.FINGERPRINT)).append("</td></tr>");
        sb.append("<tr><td>地址</td><td>").append(esc(Net.primaryIp(ctx))).append(':')
                .append(App.httpPort).append("</td></tr>");
        sb.append("<tr><td>能力等级</td><td class=y>").append(esc(caps.optString("level")))
                .append("</td></tr>");
        sb.append("<tr><td>ADB</td><td>").append(Report.section("adbResult").optBoolean("success")
                ? "<span class=y>已开启 端口 " + Report.section("adbResult").optInt("port") + "</span>"
                : "<span class=n>未开启</span>").append("</td></tr>");
        sb.append("<tr><td>平台 testkey</td><td>")
                .append(yn(Report.section("certs").optBoolean("platformIsAospTestkey")))
                .append("</td></tr>");
        sb.append("<tr><td>OTA testkey</td><td>")
                .append(yn(Report.section("certs").optBoolean("otaIsAospTestkey")))
                .append("</td></tr>");
        sb.append("<tr><td>signature 权限</td><td>")
                .append(Report.section("perms").optInt("signatureGranted")).append('/')
                .append(Report.section("perms").optInt("signatureTotal")).append("</td></tr>");
        sb.append("<tr><td>SELinux</td><td>")
                .append(esc(Report.section("selinux").optString("getenforceOut"))).append("</td></tr>");
        sb.append("<tr><td>su</td><td>")
                .append(yn(Report.section("binaries").optBoolean("hasSu"))).append("</td></tr>");
        sb.append("<tr><td>辅助服务</td><td>").append(yn(Ops.accessibilityRunning())).append("</td></tr>");
        sb.append("</table>");
        sb.append("<h2>能力</h2><pre>").append(esc(caps.toString())).append("</pre>");
        sb.append("<h2>判定</h2><pre>").append(esc(Report.section("verdict").toString()))
                .append("</pre>");
        sb.append("<h2>接口</h2><pre>").append(esc(ReportWriter.agentReadme(ctx))).append("</pre>");
        sb.append("<h2>日志（末 200 行）</h2><pre>");
        String[] ls = Report.logText().split("\n");
        for (int i = Math.max(0, ls.length - 200); i < ls.length; i++) sb.append(esc(ls[i])).append('\n');
        sb.append("</pre>");
        sb.append("<p><a href=/stage>全量 JSON</a> · <a href=/summary.txt>判定摘要</a> · ")
                .append("<a href=/packages>包列表</a> · <a href=/props>属性</a> · ")
                .append("<a href=/screenshot.png>截屏</a> · <a href=/help>接口说明</a></p>");
        return sb.toString();
    }

    private static String yn(boolean b) {
        return b ? "<span class=y>是</span>" : "<span class=n>否</span>";
    }

    private static String esc(String s) {
        if (s == null) return "";
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }
}

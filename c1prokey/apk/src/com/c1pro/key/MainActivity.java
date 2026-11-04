package com.c1pro.key;

import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.Button;
import android.widget.ScrollView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/**
 * 屏幕出口 —— "人作为信息中转"时的唯一界面，也是无网络/无 U 盘时的最后手段。
 *
 * 设计要点：
 *  - 20 个板块，每板块按屏幕实际高度自动分页；遥控器 左/右 翻页，数字键跳板块；
 *  - **自动翻页**：25 秒无按键后每 6 秒翻一页，走完全部板块后刷新数据再循环
 *    → 人只要用手机对着投影画面录一段视频，就能把全部信息带回来；
 *  - 板块文本**按需计算**（不在 onCreate 里一次性全算），避免 PackageManager 查询卡死主线程；
 *  - 每 2 秒刷新当前板块，所以后台侦察/开 ADB 的进展会实时出现在屏幕上；
 *  - 顶部常驻大字：本机 IP:端口 + 判定一行 + 能力一行。
 */
public class MainActivity extends Activity {

    private static final int REQ_PROJECTION = 4242;
    private static final int REQ_STORAGE = 4243;
    private static final int SECTION_COUNT = 22;

    private static final String[] NAMES = {
            "概览", "判定", "证书", "权限", "ADB结果", "SELinux", "属性", "端口",
            "二进制", "工程页靶子", "系统包", "用户包", "硬件", "网络",
            "存储与报告", "分区", "init.rc", "挂载表", "HDMI输入", "投屏能力",
            "操作指引", "日志"
    };

    private TextView ipView, verdictView, logView;
    private ScrollView scroll;
    private final Handler ui = new Handler(Looper.getMainLooper());

    private int section = 0;
    private int page = 0;
    private int linesPerPage = 18;
    private volatile boolean autoPage = true;
    private long lastKey = System.currentTimeMillis();

    /** 昂贵板块的缓存，避免每 2 秒重查 PackageManager。 */
    private String cacheSys, cacheUser;
    private long cacheAt;
    private List<java.io.File> cacheDirs;
    private long cacheDirsAt;
    private String cachePart;
    private long cachePartAt;

    // ---- 渲染缓存：所有重活（PackageManager 查询、磁盘 IO、目录枚举）都在后台线程做，
    //      UI 线程只做 setText 与纯字符串分页。否则 200+ 次 binder 往返足以在
    //      1GB 的 RK3326 上触发 ANR。
    private volatile boolean destroyed = false;
    private volatile String vIp = "正在获取 IP …";
    private volatile String vVerdict = "侦察中 …";
    private volatile String vBody = "(正在生成…)";
    private volatile int vBodySection = -1;
    private Thread feeder;

    private List<java.io.File> dirsCached(Context c) {
        long now = System.currentTimeMillis();
        if (cacheDirs == null || now - cacheDirsAt > 10000) {
            cacheDirs = ReportWriter.writableDirs(c);
            cacheDirsAt = now;
        }
        return cacheDirs;
    }

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        setContentView(R.layout.main);
        ipView = (TextView) findViewById(R.id.ip);
        verdictView = (TextView) findViewById(R.id.verdict);
        logView = (TextView) findViewById(R.id.log);
        scroll = (ScrollView) findViewById(R.id.scroll);

        // 日志回调只做"标脏"，真正的刷新交给 2 秒定时器 —— 避免每行日志都 post 一次 UI
        Report.sink = new Report.Sink() {
            public void onLine(String line) {
                dirty = true;
            }
        };

        bind(R.id.b_recon, new View.OnClickListener() {
            public void onClick(View v) {
                toast("重跑完整流程（侦察→开ADB→写报告）…");
                runPipelineAsync();
            }
        });
        bind(R.id.b_adb, new View.OnClickListener() {
            public void onClick(View v) {
                toast("尝试开 ADB…");
                new Thread(new Runnable() {
                    public void run() {
                        Context c = getApplicationContext();
                        AdbOpener.runAll(c);
                        Ops.refreshCapabilities(c);
                        ReportWriter.writeAll(c);
                        dirty = true;
                    }
                }, "c1key-ui-adb").start();
            }
        });
        bind(R.id.b_svc, new View.OnClickListener() {
            public void onClick(View v) {
                RemoteService.start(getApplicationContext());
                toast("服务已启动 " + Net.primaryIp(MainActivity.this) + ":" + App.httpPort);
            }
        });
        bind(R.id.b_screen, new View.OnClickListener() {
            public void onClick(View v) {
                requestProjection();
            }
        });
        bind(R.id.b_save, new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        List<String> w = ReportWriter.forceWriteAll(getApplicationContext());
                        toast("已写 " + w.size() + " 个文件到所有可写目录（含 U 盘）");
                        dirty = true;
                    }
                }, "c1key-ui-save").start();
            }
        });
        bind(R.id.b_a11y, new View.OnClickListener() {
            public void onClick(View v) {
                new Thread(new Runnable() {
                    public void run() {
                        String r = Ops.enableAccessibility(getApplicationContext());
                        if (r.startsWith("SKIP")) {
                            toast("需要手动开启：正在跳到无障碍设置");
                            AdbOpener.openAccessibilitySettings(getApplicationContext());
                        } else {
                            toast("辅助服务已开启");
                        }
                        dirty = true;
                    }
                }, "c1key-ui-a11y").start();
            }
        });

        // 不在启动时请求存储权限：报告只写 getExternalFilesDirs()（API 28 上不需要任何权限），
        // 而权限弹窗是个系统 Activity，会**盖住屏幕出口**——投影仪只有遥控器，
        // 没人点"允许"它就一直挡着报告界面。

        computeLinesPerPage();
        startFeeder();

        RemoteService.start(getApplicationContext());
        // 服务是异步起来的；3 秒后若仍未起来（被后台启动限制拦住），界面自己跑一遍流程
        ui.postDelayed(new Runnable() {
            public void run() {
                if (destroyed) return;
                if (RemoteService.instance == null && !Recon.isRunning()) {
                    Report.log("[!] 服务未起来，改由界面线程跑完整流程");
                    runPipelineAsync();
                }
            }
        }, 3000);

        Report.log("MainActivity 已显示；自动翻页=" + autoPage
                + "；遥控器 左/右=翻页，上/下=换板块，菜单=开关自动翻页，OK=重跑");
    }

    /**
     * 后台渲染线程：每 1.5 秒算好"头部两行 + 当前板块正文"，再 post 给 UI 只做 setText。
     * 所有 PackageManager 查询、磁盘 IO、目录枚举都发生在这里，不在 UI 线程 ——
     * 否则 200+ 次 binder 往返足以在 1GB 的 RK3326 上触发 ANR。
     * 同时负责自动翻页计时。
     */
    private void startFeeder() {
        feeder = new Thread(new Runnable() {
            public void run() {
                int tick = 0;
                while (!destroyed) {
                    try {
                        Context c = getApplicationContext();
                        if (vBodySection != section) {
                            vBodySection = section;
                            vBody = sectionText(section);
                        } else if (dirty) {
                            vBody = sectionText(section);
                        }
                        vIp = buildIpLine(c);
                        vVerdict = buildVerdictLine(c);
                        dirty = false;
                        ui.post(new Runnable() {
                            public void run() {
                                if (!destroyed) applyToViews();
                            }
                        });
                        // 自动翻页：25 秒无按键后，每 4 个 tick（约 6 秒）翻一页
                        tick++;
                        if (autoPage && System.currentTimeMillis() - lastKey > 25000 && tick % 4 == 0) {
                            ui.post(new Runnable() {
                                public void run() {
                                    if (!destroyed) nextPage();
                                }
                            });
                        }
                        Thread.sleep(1500);
                    } catch (InterruptedException ie) {
                        return;
                    } catch (Throwable t) {
                        Report.log("[!] feeder: " + t);
                        try {
                            Thread.sleep(3000);
                        } catch (InterruptedException ignored) {
                            return;
                        }
                    }
                }
            }
        }, "c1key-feeder");
        feeder.setDaemon(true);
        feeder.start();
    }

    private String buildIpLine(Context c) {
        try {
            int adbPort = Report.section("adbResult").optInt("port", -1);
            StringBuilder sb = new StringBuilder();
            sb.append(Net.primaryIp(c)).append(':').append(App.httpPort);
            if (adbPort > 0) sb.append("   ADB:").append(adbPort);
            sb.append("   UDP:").append(App.udpPort);
            return sb.toString();
        } catch (Throwable t) {
            return vIp;
        }
    }

    private String buildVerdictLine(Context c) {
        try {
            String v = Report.section("verdict").optString("oneLine");
            if (v.isEmpty()) v = "侦察中…（按 OK 键或「重跑侦察」可手动触发）";
            String tok = RemoteService.token;
            return v + "\n" + Ops.capabilityLine(c)
                    + (tok == null || tok.isEmpty() ? "" : ("\ntoken=" + tok));
        } catch (Throwable t) {
            return vVerdict;
        }
    }

    /** 只在 UI 线程调用：纯 setText + 字符串分页，不做任何 IO / binder。 */
    private void applyToViews() {
        try {
            ipView.setText(vIp);
            verdictView.setText(vVerdict);
            computeLinesPerPage();
            String body = vBody == null ? "(空)" : vBody;
            String[] lines = body.split("\n", -1);
            // 页数与每页行数必须用同一个 per：之前 pages 用 linesPerPage 算、
            // 渲染却只画 linesPerPage-2 行，等于每页固定丢 2 行（屏幕是最后的证据出口，不能丢）
            int per = Math.max(1, linesPerPage - 2);
            int pages = Math.max(1, (lines.length + per - 1) / per);
            if (page >= pages) page = pages - 1;
            if (page < 0) page = 0;
            StringBuilder sb = new StringBuilder();
            sb.append("【").append(NAMES[section]).append("】 板块 ")
                    .append(section + 1).append('/').append(SECTION_COUNT)
                    .append("  页 ").append(page + 1).append('/').append(pages)
                    .append("  自动翻页:").append(autoPage ? "开" : "关")
                    .append("  ←/→翻页 ↑/↓换板块 OK重跑\n");
            sb.append("──────────────────────────────────────────\n");
            int from = page * per;
            int to = Math.min(lines.length, from + per);
            for (int i = from; i < to; i++) sb.append(lines[i]).append('\n');
            logView.setText(sb.toString());
            scroll.scrollTo(0, 0);
        } catch (Throwable t) {
            try {
                logView.setText("渲染失败: " + t);
            } catch (Throwable ignored) {
            }
        }
    }

    /** 后台 feeder 与 UI 之间的"有新数据"标志。 */
    private volatile boolean dirty = true;

    private void bind(int id, View.OnClickListener l) {
        Button btn = (Button) findViewById(id);
        if (btn != null) {
            btn.setOnClickListener(l);
            btn.setFocusable(true);
            btn.setFocusableInTouchMode(false);
        }
    }

    private void runPipelineAsync() {
        new Thread(new Runnable() {
            public void run() {
                Context c = getApplicationContext();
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
                    Report.log("★ 手动流程完成");
                } catch (Throwable t) {
                    Report.log("[!!] pipeline: " + t);
                } finally {
                    try { if (wl != null && wl.isHeld()) wl.release(); } catch (Throwable ignored) {}
                }
                dirty = true;
            }
        }, "c1key-ui-pipeline").start();
    }

    private void requestProjection() {
        try {
            Intent i = Media.captureIntent(this);
            if (i == null) {
                toast("本机无 MEDIA_PROJECTION_SERVICE");
                return;
            }
            startActivityForResult(i, REQ_PROJECTION);
        } catch (Throwable t) {
            toast("投屏授权失败: " + t);
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == REQ_PROJECTION) {
            if (res == RESULT_OK && data != null) {
                Media.initProjection(this, res, data);
                toast(Media.projectionReady() ? "投屏已就绪，/screenshot.png 与 /stream 可用"
                        : "投屏初始化失败（看日志板块）");
            } else {
                toast("投屏授权被取消（res=" + res + "）；可让辅助服务自动点「立即开始」");
            }
            dirty = true;
        } else if (req == REQ_STORAGE) {
            dirty = true;
        }
    }

    // ------------------------------------------------------------ 分页渲染

    /**
     * 每页行数按实际可用高度算。
     * 不用 TextView.getLineHeight()——那是 API 28 才有的方法，而 minSdk 是 26，
     * 在 API 26/27 上会 NoSuchMethodError。改用 API 1 就有的 Paint.getFontMetricsInt。
     */
    private void computeLinesPerPage() {
        try {
            int h = scroll.getHeight();
            android.graphics.Paint paint = logView.getPaint();
            if (paint == null) return;
            android.graphics.Paint.FontMetricsInt fm = paint.getFontMetricsInt();
            int lh = fm.descent - fm.ascent;
            if (lh <= 0) {
                float ts = logView.getTextSize();
                lh = (int) Math.ceil(ts * 1.2f);
            }
            if (h > 0 && lh > 0) linesPerPage = Math.max(6, (h - 20) / lh);
        } catch (Throwable ignored) {
        }
    }

    /** 当前缓存正文的总页数（纯字符串运算，可在 UI 线程调用）。 */
    private int pageCount() {
        String body = vBody == null ? "" : vBody;
        int lines = body.split("\n", -1).length;
        int per = Math.max(1, linesPerPage - 2);
        return Math.max(1, (lines + per - 1) / per);
    }

    private void nextPage() {
        int pages = pageCount();
        if (page + 1 < pages) {
            page++;
        } else {
            page = 0;
            section = (section + 1) % SECTION_COUNT;
            vBodySection = -1;          // 让 feeder 重算新板块
            vBody = "(正在生成 " + NAMES[section] + " …)";
            if (section == 0) {
                cacheSys = null;
                cacheUser = null;
                Report.logQuiet("自动翻页走完一轮，刷新数据");
                new Thread(new Runnable() {
                    public void run() {
                        try {
                            Ops.refreshCapabilities(getApplicationContext());
                            ReportWriter.writeAll(getApplicationContext());
                        } catch (Throwable ignored) {
                        }
                        dirty = true;
                    }
                }, "c1key-cycle").start();
            }
        }
        applyToViews();
    }

    private void prevPage() {
        if (page > 0) {
            page--;
        } else {
            section = (section - 1 + SECTION_COUNT) % SECTION_COUNT;
            vBodySection = -1;
            vBody = "(正在生成 " + NAMES[section] + " …)";
            page = 0;
        }
        applyToViews();
    }

    /** 换板块（↑/↓ 与数字键）。 */
    private void gotoSection(int idx) {
        if (idx < 0) idx = SECTION_COUNT - 1;
        if (idx >= SECTION_COUNT) idx = 0;
        section = idx;
        page = 0;
        vBodySection = -1;
        vBody = "(正在生成 " + NAMES[section] + " …)";
        applyToViews();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        lastKey = System.currentTimeMillis();
        int kc = e.getKeyCode();
        if (kc == KeyEvent.KEYCODE_DPAD_RIGHT || kc == KeyEvent.KEYCODE_PAGE_DOWN
                || kc == KeyEvent.KEYCODE_MEDIA_NEXT || kc == KeyEvent.KEYCODE_CHANNEL_UP) {
            nextPage();
            return true;
        }
        if (kc == KeyEvent.KEYCODE_DPAD_LEFT || kc == KeyEvent.KEYCODE_PAGE_UP
                || kc == KeyEvent.KEYCODE_MEDIA_PREVIOUS || kc == KeyEvent.KEYCODE_CHANNEL_DOWN) {
            prevPage();
            return true;
        }
        // ↑/↓ = 换板块（能走完全部 20 个板块；数字键只能到前 10 个）
        if (kc == KeyEvent.KEYCODE_DPAD_DOWN) {
            gotoSection(section + 1);
            return true;
        }
        if (kc == KeyEvent.KEYCODE_DPAD_UP) {
            gotoSection(section - 1);
            return true;
        }
        if (kc == KeyEvent.KEYCODE_MENU || kc == KeyEvent.KEYCODE_M) {
            autoPage = !autoPage;
            toast("自动翻页: " + (autoPage ? "开" : "关"));
            applyToViews();
            return true;
        }
        if (kc >= KeyEvent.KEYCODE_0 && kc <= KeyEvent.KEYCODE_9) {
            int idx = kc - KeyEvent.KEYCODE_0;
            if (idx == 0) idx = 10;          // 0 键跳到第 10 个板块
            gotoSection(idx - 1);
            return true;
        }
        if (kc == KeyEvent.KEYCODE_R || kc == KeyEvent.KEYCODE_DPAD_CENTER
                || kc == KeyEvent.KEYCODE_ENTER) {
            cacheSys = null;
            cacheUser = null;
            runPipelineAsync();
            toast("重跑完整流程…");
            return true;
        }
        if (kc == KeyEvent.KEYCODE_S) {
            new Thread(new Runnable() {
                public void run() {
                    ReportWriter.forceWriteAll(getApplicationContext());
                    dirty = true;
                }
            }, "c1key-key-save").start();
            toast("正在写报告到所有可写目录…");
            return true;
        }
        if (kc == KeyEvent.KEYCODE_A) {
            new Thread(new Runnable() {
                public void run() {
                    Context c = getApplicationContext();
                    AdbOpener.runAll(c);
                    Ops.refreshCapabilities(c);
                    ReportWriter.writeAll(c);
                    dirty = true;
                }
            }, "c1key-key-adb").start();
            toast("尝试开 ADB…");
            return true;
        }
        if (kc == KeyEvent.KEYCODE_E) {
            String r = Ops.enableAccessibility(getApplicationContext());
            toast(r.startsWith("SKIP") ? "无 WRITE_SECURE_SETTINGS：请在设置里手动开启" : "辅助服务已开启");
            if (r.startsWith("SKIP")) AdbOpener.openAccessibilitySettings(getApplicationContext());
            return true;
        }
        if (kc == KeyEvent.KEYCODE_P) {
            requestProjection();
            return true;
        }
        if (kc == KeyEvent.KEYCODE_W) {
            dirty = true;
            vBodySection = -1;
            applyToViews();
            toast("已刷新");
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    private void toast(final String s) {
        ui.post(new Runnable() {
            public void run() {
                try {
                    android.widget.Toast.makeText(MainActivity.this, s,
                            android.widget.Toast.LENGTH_SHORT).show();
                } catch (Throwable ignored) {
                }
            }
        });
        Report.logQuiet("[UI] " + s);
    }

    @Override
    protected void onDestroy() {
        // 必须先置 destroyed：feeder 循环每轮结束都会重新 post/继续，
        // 只 removeCallbacks 挡不住"正在执行中"的那一轮，会导致 Activity 泄漏 + 每 1.5 秒永久空转。
        destroyed = true;
        Report.sink = null;
        try {
            if (feeder != null) feeder.interrupt();
        } catch (Throwable ignored) {
        }
        ui.removeCallbacksAndMessages(null);
        super.onDestroy();
    }

    // ------------------------------------------------------------ 板块（按需计算）

    private String sectionText(int i) {
        Context c = getApplicationContext();
        try {
            switch (i) {
                case 0: return secOverview(c);
                case 1: return secVerdict(c);
                case 2: return secCerts();
                case 3: return secPerms();
                case 4: return secAdb();
                case 5: return secSelinux();
                case 6: return secProps();
                case 7: return secPorts();
                case 8: return secBinaries();
                case 9: return secEngineer();
                case 10: return secPackages(c, true);
                case 11: return secPackages(c, false);
                case 12: return secHardware();
                case 13: return secNetwork();
                case 14: return secStorage(c);
                case 15: return secPartitions(c);
                case 16: return secInitRc();
                case 17: return secMounts();
                case 18: return secHdmi();
                case 19: return secCast(c);
                case 20: return secGuide();
                case 21: return Report.logTail(900);
                default: return "(未知板块)";
            }
        } catch (Throwable t) {
            return "[板块 " + i + " 生成失败: " + t + "]";
        }
    }

    private String secOverview(Context c) {
        StringBuilder sb = new StringBuilder();
        JSONObject bd = Report.section("build");
        JSONObject n = Report.section("network");
        sb.append("设备型号   : ").append(bd.optString("MANUFACTURER")).append(' ')
                .append(bd.optString("MODEL")).append('\n');
        sb.append("设备/板子  : ").append(bd.optString("DEVICE")).append(" / ")
                .append(bd.optString("BOARD")).append(" / ").append(bd.optString("HARDWARE")).append('\n');
        sb.append("系统指纹   : ").append(bd.optString("FINGERPRINT")).append('\n');
        sb.append("Android    : ").append(bd.optString("RELEASE")).append("  SDK ")
                .append(bd.optInt("SDK_INT")).append("  补丁 ").append(bd.optString("SECURITY_PATCH")).append('\n');
        sb.append("内核       : ").append(bd.optString("KERNEL")).append('\n');
        sb.append("构建标签   : ").append(bd.optString("TAGS")).append("   类型 ")
                .append(bd.optString("TYPE")).append('\n');
        sb.append("ABI        : ").append(bd.optJSONArray("SUPPORTED_ABIS")).append('\n');
        sb.append('\n');
        sb.append("本机 IP    : ").append(n.optJSONArray("ipv4All")).append('\n');
        sb.append("Wi-Fi      : ").append(n.optString("ssid")).append("  ")
                .append(n.optString("wifiIp")).append('\n');
        sb.append("HTTP 端口  : ").append(App.httpPort).append("   UDP 信标: ")
                .append(App.udpPort).append('\n');
        sb.append("服务状态   : ").append(RemoteService.instance != null ? "运行中" : "未运行")
                .append("   HTTP: ")
                .append(RemoteService.instance != null ? "见端口" : "-").append('\n');
        sb.append("辅助服务   : ").append(Ops.accessibilityRunning() ? "已连接" : "未连接").append('\n');
        sb.append("投屏授权   : ").append(Media.projectionReady() ? "已就绪" : "未授权").append('\n');
        sb.append('\n');
        sb.append("能力等级   : ").append(Ops.capabilities(c).optString("level")).append('\n');
        sb.append(Ops.capabilityLine(c)).append('\n');
        sb.append('\n');
        // 点播配置地址直接上屏：人不用连网络也能抄给 FongMi
        sb.append(TvBox.banner()).append('\n');
        sb.append('\n');
        sb.append("报告目录（U 盘插回电脑即可取走）:\n");
        for (java.io.File d : dirsCached(c)) {
            sb.append("   ").append(d.getAbsolutePath()).append('\n');
        }
        return sb.toString();
    }

    private String secVerdict(Context c) {
        StringBuilder sb = new StringBuilder();
        JSONObject v = Report.section("verdict");
        sb.append("平台证书 == AOSP testkey : ")
                .append(v.optBoolean("platformIsAospTestkey") ? "是 OK" : "否 X").append('\n');
        sb.append("OTA 证书 == AOSP testkey : ")
                .append(v.optBoolean("otaIsAospTestkey") ? "是 OK" : "否 X").append('\n');
        sb.append("SELinux permissive       : ")
                .append(v.optBoolean("selinuxPermissive") ? "是 OK" : "否（enforcing）").append('\n');
        sb.append("发现 su                  : ")
                .append(v.optBoolean("hasSu") ? "是 OK" : "否").append('\n');
        sb.append("ADB 端口已在监听         : ")
                .append(v.optBoolean("adbAlreadyListening") ? "是 OK" : "否").append('\n');
        sb.append("signature 权限已授予     : ")
                .append(v.optInt("signatureGranted")).append('\n');
        sb.append("ro.debuggable            : ").append(v.optBoolean("roDebuggable")).append('\n');
        sb.append("adb_enabled 设置项       : ").append(v.optInt("adbEnabledSetting")).append('\n');
        sb.append('\n').append("可用路线：\n");
        JSONArray rs = v.optJSONArray("routes");
        if (rs != null) for (int i = 0; i < rs.length(); i++) {
            sb.append("  ").append(rs.optString(i)).append('\n');
        }
        sb.append('\n').append("能力明细：\n").append(pretty(Ops.capabilities(c))).append('\n');
        return sb.toString();
    }

    private String secCerts() {
        StringBuilder sb = new StringBuilder();
        JSONObject c = Report.section("certs");
        sb.append("平台证书(android 包) SHA-256:\n  ").append(c.optJSONArray("platformSha256")).append('\n');
        sb.append("AOSP platform testkey 参考值:\n  ").append(Recon.AOSP_PLATFORM_SHA256).append('\n');
        sb.append("匹配: ").append(c.optBoolean("platformIsAospTestkey") ? "是 OK" : "否 X").append("\n\n");
        sb.append("framework-res.apk SHA-256:\n  ").append(c.optString("frameworkResSha256")).append('\n');
        sb.append("匹配: ").append(c.optBoolean("frameworkResIsAospTestkey") ? "是 OK" : "否 X").append("\n\n");
        sb.append("本 APK 自身签名 SHA-256:\n  ").append(c.optJSONArray("selfSha256")).append('\n');
        sb.append("本 APK 是平台密钥签名: ")
                .append(c.optBoolean("selfSignedWithAospPlatform")
                        ? "是 OK（应能拿到 signature 权限）" : "否（这是普通签名变体）")
                .append("\n\n");
        sb.append("OTA 证书 (otacerts.zip):\n").append(prettyArr(c.optJSONArray("otaCerts"))).append('\n');
        sb.append("OTA 证书 == AOSP testkey: ")
                .append(c.optBoolean("otaIsAospTestkey") ? "是 OK → 可自制 OTA 包刷机" : "否 X").append('\n');
        sb.append("\n/system/etc/security 目录:\n  ").append(c.optJSONArray("systemEtcSecurity")).append('\n');
        sb.append("\nAOSP 参考指纹（供人工比对）:\n");
        sb.append("  platform ").append(Recon.AOSP_PLATFORM_SHA256).append('\n');
        sb.append("  testkey  ").append(Recon.AOSP_TESTKEY_SHA256).append('\n');
        sb.append("  media    ").append(Recon.AOSP_MEDIA_SHA256).append('\n');
        sb.append("  shared   ").append(Recon.AOSP_SHARED_SHA256).append('\n');
        return sb.toString();
    }

    private String secPerms() {
        StringBuilder sb = new StringBuilder();
        JSONObject p = Report.section("perms");
        sb.append("signature 权限: ").append(p.optInt("signatureGranted")).append('/')
                .append(p.optInt("signatureTotal")).append('\n');
        sb.append("uid=").append(p.optInt("uid")).append("  isSystemUid=")
                .append(p.optBoolean("isSystemUid")).append("\n\n");
        JSONObject d = p.optJSONObject("detail");
        if (d != null) {
            java.util.Iterator<String> it = d.keys();
            while (it.hasNext()) {
                String k = it.next();
                sb.append(d.optBoolean(k) ? "  [有] " : "  [无] ").append(k).append('\n');
            }
        }
        sb.append("\n普通权限:\n");
        JSONObject nn = p.optJSONObject("normal");
        if (nn != null) {
            java.util.Iterator<String> it = nn.keys();
            while (it.hasNext()) {
                String k = it.next();
                sb.append(nn.optBoolean(k) ? "  [有] " : "  [无] ").append(k).append('\n');
            }
        }
        sb.append("\n说明：若「证书」板块显示平台证书匹配、但这里全是[无]，\n")
                .append("说明装的是普通签名变体 → 请改装 C1ProKey-platform.apk。\n");
        return sb.toString();
    }

    private String secAdb() {
        StringBuilder sb = new StringBuilder();
        JSONObject r = Report.section("adbResult");
        sb.append("成功: ").append(r.optBoolean("success") ? "是 OK" : "否 X").append('\n');
        sb.append("端口: ").append(r.optInt("port", -1)).append('\n');
        sb.append("连接命令: ").append(r.optString("connectHint")).append('\n');
        sb.append("adb_enabled=").append(r.optInt("adbEnabledSetting"))
                .append("  init.svc.adbd=").append(r.optString("initSvcAdbd")).append('\n');
        sb.append("当前 LISTEN: ").append(r.optJSONArray("listenNow")).append("\n\n");
        JSONArray a = r.optJSONArray("attempts");
        if (a == null) a = Report.data.optJSONArray("adbAttempts");
        if (a != null && a.length() > 0) {
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null) continue;
                sb.append(o.optBoolean("ok") ? "[成功] " : "[失败] ").append(o.optString("name")).append('\n');
                sb.append("    ").append(o.optString("detail")).append("\n\n");
            }
        } else {
            sb.append("(尚未执行开 ADB 尝试；按 OK 键对应的「开 ADB」按钮，或等自动流程跑完)\n");
        }
        return sb.toString();
    }

    private String secSelinux() {
        JSONObject s = Report.section("selinux");
        StringBuilder sb = new StringBuilder();
        sb.append("enforce 原始值 : ").append(s.optString("enforceRaw")).append('\n');
        sb.append("permissive     : ").append(s.optBoolean("permissive")).append('\n');
        sb.append("getenforce 输出: ").append(s.optString("getenforceOut")).append('\n');
        sb.append("getenforce 退出: ").append(s.optInt("getenforceExit")).append('\n');
        sb.append("exec 可用      : ").append(s.optBoolean("execWorks")).append('\n');
        sb.append("exec 错误      : ").append(s.optString("getenforceErr")).append('\n');
        sb.append("本进程上下文   : ").append(s.optString("myContext")).append('\n');
        sb.append("ro.build.selinux: ").append(s.optString("roBuildSelinux")).append('\n');
        sb.append("ro.boot.selinux : ").append(s.optString("roBootSelinux")).append('\n');
        sb.append("verifiedboot    : ").append(s.optString("roBootVerifiedBoot")).append('\n');
        sb.append("flash.locked    : ").append(s.optString("roBootFlashLocked")).append('\n');
        sb.append("ro.debuggable   : ").append(s.optString("roDebuggable")).append('\n');
        sb.append("ro.secure       : ").append(s.optString("roSecure")).append('\n');
        sb.append("ro.adb.secure   : ").append(s.optString("roAdbSecure")).append('\n');
        return sb.toString();
    }

    private String secProps() {
        JSONObject p = Report.section("props");
        StringBuilder sb = new StringBuilder();
        sb.append("属性总数: ").append(p.optInt("count"))
                .append("  exec getprop 可用: ").append(p.optBoolean("execGetpropWorked")).append("\n\n");
        sb.append("【关键属性】\n").append(pretty(p.optJSONObject("interesting"))).append("\n\n");
        sb.append("【可疑属性（名字含 adb/debug/factory/root）】\n")
                .append(pretty(p.optJSONObject("suspicious"))).append('\n');
        return sb.toString();
    }

    private String secPorts() {
        JSONObject l = Report.section("listenPorts");
        StringBuilder sb = new StringBuilder();
        sb.append("全部 LISTEN 端口:\n  ").append(l.optJSONArray("all")).append("\n\n");
        sb.append("tcp : ").append(l.optJSONArray("tcp")).append('\n');
        sb.append("tcp6: ").append(l.optJSONArray("tcp6")).append("\n\n");
        sb.append("5555 在听: ").append(l.optBoolean("has5555")).append('\n');
        sb.append("3268 在听: ").append(l.optBoolean("has3268")).append('\n');
        sb.append("5037 在听: ").append(l.optBoolean("has5037")).append("\n\n");
        sb.append("实时端口: ").append(Recon.currentListenPorts()).append('\n');
        return sb.toString();
    }

    private String secBinaries() {
        JSONObject b = Report.section("binaries");
        StringBuilder sb = new StringBuilder();
        sb.append("发现 su: ").append(b.optBoolean("hasSu")).append("  ")
                .append(b.optJSONArray("suFound")).append("\n\n");
        sb.append("值得注意的二进制:\n  ").append(prettyArr(b.optJSONArray("notable"))).append("\n\n");
        JSONObject dirs = b.optJSONObject("dirs");
        if (dirs != null) {
            java.util.Iterator<String> it = dirs.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.endsWith("_count")) sb.append(k).append(" = ").append(dirs.optInt(k)).append('\n');
            }
            sb.append('\n');
            it = dirs.keys();
            while (it.hasNext()) {
                String k = it.next();
                if (k.endsWith("_count")) continue;
                sb.append("== ").append(k).append(" ==\n");
                JSONArray a = dirs.optJSONArray(k);
                if (a != null) {
                    StringBuilder line = new StringBuilder("  ");
                    for (int i = 0; i < a.length(); i++) {
                        line.append(a.optString(i)).append(' ');
                        if (line.length() > 110) {
                            sb.append(line).append('\n');
                            line = new StringBuilder("  ");
                        }
                    }
                    sb.append(line).append('\n');
                }
            }
        }
        return sb.toString();
    }

    private String secEngineer() {
        JSONObject c = Report.section("components");
        StringBuilder sb = new StringBuilder();
        sb.append("开发者选项 Intent 可解析: ")
                .append(c.optBoolean("devSettingsIntentResolves")).append('\n');
        sb.append("目标: ").append(c.optString("devSettingsTarget")).append('\n');
        sb.append("候选: ").append(c.optJSONArray("devCandidates")).append("\n\n");
        sb.append("HOME 桌面: ").append(c.optJSONArray("homeActivities")).append("\n\n");
        sb.append("升级相关包: ").append(prettyArr(c.optJSONArray("updaterPackages"))).append("\n\n");
        sb.append("TvInput 相关包: ").append(prettyArr(c.optJSONArray("tvInputPackages"))).append('\n');
        sb.append("hasSystemFeature(live_tv): ").append(c.optBoolean("hasLiveTvFeature")).append('\n');
        sb.append("hasSystemFeature(leanback): ").append(c.optBoolean("hasLeanbackFeature")).append("\n\n");
        sb.append("工程/工厂 Activity 靶子（").append(c.optInt("engineerCount")).append(" 个）:\n");
        JSONArray a = c.optJSONArray("engineerActivities");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            sb.append("  ").append(o.optString("pkg")).append('/').append(o.optString("activity"))
                    .append("  exported=").append(o.optBoolean("exported"))
                    .append(" enabled=").append(o.optBoolean("enabled"))
                    .append(o.optString("permission").isEmpty() ? ""
                            : (" perm=" + o.optString("permission")))
                    .append('\n');
        }
        sb.append("\n远程启动某个靶子: POST /activity?pkg=<pkg>&cls=<activity>\n");
        sb.append("远程自动拨开关  : POST /a11y/click?text=ADB\n");
        return sb.toString();
    }

    private String secPackages(Context c, boolean systemOnly) {
        long now = System.currentTimeMillis();
        if (cacheSys == null || now - cacheAt > 30000) {
            StringBuilder s1 = new StringBuilder(), s2 = new StringBuilder();
            List<Pkg.PackageLite> all = Pkg.list(c);
            int sys = 0;
            for (Pkg.PackageLite p : all) {
                if (p.system) {
                    sys++;
                    s1.append(p.enabled ? "  " : "  [已冻结] ").append(p.pkg).append('\n');
                } else {
                    s2.append("  ").append(p.pkg).append("  ").append(p.version).append('\n');
                }
            }
            cacheSys = "总计 " + all.size() + " 个包（系统 " + sys + " / 用户 "
                    + (all.size() - sys) + "）\n\n== 系统包 ==\n" + s1;
            cacheUser = "总计 " + all.size() + " 个包（系统 " + sys + " / 用户 "
                    + (all.size() - sys) + "）\n\n== 用户包 ==\n" + s2;
            cacheAt = now;
        }
        return systemOnly ? cacheSys : cacheUser;
    }

    private String secHardware() {
        JSONObject h = Report.section("hardware");
        StringBuilder sb = new StringBuilder();
        sb.append("总内存 : ").append(h.optLong("totalMemMB")).append(" MB\n");
        sb.append("可用   : ").append(h.optLong("availMemMB")).append(" MB\n");
        sb.append("低内存 : ").append(h.optBoolean("lowMemory")).append('\n');
        sb.append("屏幕   : ").append(h.optInt("screenW")).append('x').append(h.optInt("screenH"))
                .append("  dpi=").append(h.optInt("densityDpi"))
                .append("  density=").append(h.optDouble("density")).append('\n');
        sb.append("/data  : ").append(h.optLong("dataTotalMB")).append(" MB 总 / ")
                .append(h.optLong("dataFreeMB")).append(" MB 空\n\n");
        sb.append("cpuinfo:\n").append(h.optString("cpuinfo")).append('\n');
        sb.append("meminfo:\n").append(h.optString("meminfo")).append('\n');
        return sb.toString();
    }

    private String secNetwork() {
        JSONObject n = Report.section("network");
        StringBuilder sb = new StringBuilder();
        sb.append("全部 IPv4 : ").append(n.optJSONArray("ipv4All")).append('\n');
        sb.append("Wi-Fi IP  : ").append(n.optString("wifiIp")).append('\n');
        sb.append("SSID      : ").append(n.optString("ssid")).append('\n');
        sb.append("BSSID     : ").append(n.optString("bssid")).append('\n');
        sb.append("MAC       : ").append(n.optString("mac")).append('\n');
        sb.append("RSSI      : ").append(n.optInt("rssi")).append("  速率 ")
                .append(n.optInt("linkSpeed")).append("Mbps\n");
        sb.append("Wi-Fi 开  : ").append(n.optBoolean("wifiEnabled")).append("\n\n");
        sb.append("网卡:\n").append(prettyArr(n.optJSONArray("interfaces"))).append("\n\n");
        sb.append("路由表:\n").append(n.optString("routes")).append('\n');
        sb.append("ARP:\n").append(n.optString("arp")).append('\n');
        return sb.toString();
    }

    private String secStorage(Context c) {
        JSONObject s = Report.section("storage");
        StringBuilder sb = new StringBuilder();
        sb.append("/storage 下的卷: ").append(s.optJSONArray("storageVolumes")).append('\n');
        sb.append("外部存储状态  : ").append(s.optString("externalState")).append('\n');
        sb.append("外部存储路径  : ").append(s.optString("externalStorageDir")).append("\n\n");
        sb.append("app 私有外部目录（写这里不需要任何权限，U 盘也在其中）:\n")
                .append(prettyArr(s.optJSONArray("appExternalDirs"))).append("\n\n");
        sb.append("实际可写目录:\n");
        for (java.io.File d : dirsCached(c)) {
            sb.append("  ").append(d.getAbsolutePath()).append('\n');
        }
        sb.append("\n已写出的报告文件:\n");
        JSONObject rf = Report.section("reportFiles");
        sb.append("  数量=").append(rf.optInt("count")).append("  目录数=")
                .append(rf.optInt("dirs")).append('\n');
        JSONArray a = rf.optJSONArray("paths");
        if (a != null) for (int i = 0; i < Math.min(a.length(), 80); i++) {
            sb.append("   ").append(a.optString(i)).append('\n');
        }
        sb.append("\nU 盘插回电脑后，报告在 <U盘>/Android/data/com.c1pro.key/files/ 下\n");
        return sb.toString();
    }

    private String secPartitions(Context c) {
        long now = System.currentTimeMillis();
        if (cachePart != null && now - cachePartAt < 15000) return cachePart;
        JSONObject p = Flash.partitions(c);
        StringBuilder sb = new StringBuilder();
        sb.append("by-name 条目: ").append(p.optInt("byNameCount")).append('\n');
        sb.append("可备份(需 su): ").append(p.optBoolean("canBackup")).append("\n\n");
        sb.append("已知分区节点:\n").append(prettyArr(p.optJSONArray("knownNodes"))).append("\n\n");
        sb.append("by-name 明细:\n").append(prettyArr(p.optJSONArray("byName"))).append("\n\n");
        sb.append("块设备挂载:\n").append(prettyArr(p.optJSONArray("mounts"))).append('\n');
        cachePart = sb.toString();
        cachePartAt = now;
        return cachePart;
    }

    private String secInitRc() {
        JSONObject r = Report.section("initRc");
        StringBuilder sb = new StringBuilder();
        sb.append("扫描文件数: ").append(r.optInt("scannedFiles"))
                .append("   命中行数: ").append(r.optInt("hitCount")).append("\n\n");
        JSONArray a = r.optJSONArray("hits");
        if (a != null) for (int i = 0; i < a.length(); i++) {
            JSONObject o = a.optJSONObject(i);
            if (o == null) continue;
            sb.append(o.optString("file")).append('\n');
            sb.append("    ").append(o.optString("line")).append('\n');
        }
        return sb.toString();
    }

    private String secMounts() {
        JSONObject m = Report.section("mounts");
        String s = m.optString("procMounts");
        return s.isEmpty() ? "(读不到 /proc/mounts)" : s;
    }

    /** HDMI 输入：探明是"软件可切"还是"硬件直通"，并给出真实组件名。 */
    private String secHdmi() {
        JSONObject h = Report.section("hdmi");
        StringBuilder sb = new StringBuilder();
        sb.append("=== HDMI 输入（本机 HDMI 口是输入，接笔记本/游戏机）===\n\n");
        sb.append("结论: ").append(h.optString("verdict", "(侦察未完成)")).append("\n\n");
        sb.append("Android 侧 TV 输入框架可用: ")
                .append(h.optBoolean("androidTvInputAvailable") ? "是" : "否").append('\n');
        org.json.JSONArray svcs = h.optJSONArray("tvInputServices");
        sb.append("\nTvInputService 组件（").append(svcs == null ? 0 : svcs.length()).append(" 个）:\n");
        if (svcs != null) for (int i = 0; i < svcs.length(); i++) sb.append("  ").append(svcs.optString(i)).append('\n');
        org.json.JSONArray ids = h.optJSONArray("inputIds");
        sb.append("\n硬件 ID 候选: ");
        if (ids != null) for (int i = 0; i < ids.length(); i++) sb.append(ids.optString(i)).append(' ');
        sb.append('\n');
        org.json.JSONArray tv = h.optJSONArray("knownTvPackages");
        sb.append("\n已知 TV 相关包: ");
        if (tv != null) for (int i = 0; i < tv.length(); i++) sb.append(tv.optString(i)).append(' ');
        sb.append("\n\ndumpsys tv_input:\n").append(h.optString("dumpsysTvInput", "(无输出)"));
        sb.append("\n\n切换命令: POST /hdmi   或   POST /hdmi?id=HW1");
        return sb.toString();
    }

    /** 投屏 / 镜像能力：DLNA、AirPlay、Miracast 三件事分开说清楚。 */
    private String secCast(Context c) {
        JSONObject k = Report.section("cast");
        StringBuilder sb = new StringBuilder();
        sb.append("=== 投屏 / 镜像能力 ===\n\n");
        sb.append("结论: ").append(k.optString("verdict", "(侦察未完成)")).append("\n\n");
        sb.append("── 三种协议分别怎么办 ──\n");
        sb.append("① DLNA/UPnP 接收（B站/优酷/爱奇艺/VLC/Emby 的「TV」按钮）\n");
        sb.append("   纯 App 层，任何第三方 App 都能做，无需 root。\n");
        sb.append("   推荐: LeanCast(Apache-2.0, 5.4MB, 无 native, minSdk21)\n");
        sb.append("         或 FongMi 自带 DLNA 接收\n\n");
        sb.append("② AirPlay 接收（iPhone/iPad/Mac 屏幕镜像）\n");
        sb.append("   也是 App 层。推荐: MiracastReceiver(MIT, 12.6MB, armeabi-v7a)\n");
        sb.append("   备选: android-airplay-server(GPL-3.0, F-Droid 上架, 27MB)\n\n");
        sb.append("③ Miracast/WFD 接收（Windows Win+K、安卓系统「投屏」整屏镜像）\n");
        sb.append("   需要系统广播 WFD IE。Google 自 Android 8.0 起在 AOSP 禁用。\n\n");
        sb.append("── 本机实测值 ──\n");
        sb.append("wifi_display_on = ").append(k.opt("wifiDisplayOn"))
                .append("   (1 = 厂商已实现 sink，第三方 App 可直接接管，不需 root)\n");
        sb.append("系统已实现 Miracast sink: ").append(k.optBoolean("miracastSinkBySystem") ? "是 ★" : "否").append('\n');
        sb.append("CONFIGURE_WIFI_DISPLAY 权限: ")
                .append(k.optBoolean("hasConfigureWifiDisplay") ? "已拿到（平台签名生效）★" : "没有").append('\n');
        sb.append("Wi-Fi P2P 支持: ").append(k.optBoolean("isP2pSupported") ? "是" : "否/未知").append('\n');
        sb.append("Wi-Fi 已开: ").append(k.optBoolean("wifiEnabled") ? "是" : "否").append('\n');
        org.json.JSONArray pages = k.optJSONArray("castSettingsPages");
        if (pages != null) {
            sb.append("\n系统投屏设置页:\n");
            for (int i = 0; i < pages.length(); i++) sb.append("  ").append(pages.optString(i)).append('\n');
        }
        sb.append("\n── 全局去广告 DNS（Android 9 内置，零安装零 root）──\n");
        sb.append("private_dns_mode = ").append(k.optString("privateDnsMode", "(未设)")).append('\n');
        sb.append("private_dns_specifier = ").append(k.optString("privateDnsSpecifier", "(未设)")).append('\n');
        sb.append("设置: POST /dns?host=dns.adguard-dns.com    关闭: POST /dns?host=off\n");
        sb.append("注: GKD 全线只出 arm64-v8a/x86_64，本机 32 位装不上，所以去广告只能走 DNS 层。\n");
        sb.append("\n── 电脑反向镜像+控制投影仪 ──\n");
        sb.append("ADB 打开后: adb connect <ip>:5555 && scrcpy   (开源 Apache-2.0, 延迟 35-70ms)\n");
        String wfd = k.optString("dumpsysWifiWfd", "");
        if (!wfd.isEmpty()) sb.append("\ndumpsys wifi 里的 WFD/P2P 线索:\n").append(wfd);
        return sb.toString();
    }

    private String secGuide() {
        StringBuilder sb = new StringBuilder();
        JSONObject v = Report.section("verdict");
        JSONObject ar = Report.section("adbResult");
        sb.append("=== 现在需要人做什么 ===\n\n");
        if (ar.optBoolean("success")) {
            sb.append("① ADB 已开启！在电脑上执行：\n     ")
                    .append(ar.optString("connectHint")).append("\n\n");
            sb.append("② 之后一切交给 agent，人不用再操作。\n");
            return sb.toString();
        }
        sb.append("情况 A：电脑和投影仪在同一 Wi-Fi\n");
        sb.append("  → 什么都不用做。agent 监听 UDP ").append(App.udpPort)
                .append(" 即可自动发现本机，然后走 HTTP 控制。\n");
        sb.append("  → 本机地址见屏幕顶部大字；也可在浏览器打开 http://<该地址>:")
                .append(App.httpPort).append("/\n\n");
        sb.append("情况 B：网络不通\n");
        sb.append("  → 把 U 盘插到投影仪上，等 30 秒，拔下来插到电脑。\n");
        sb.append("  → 报告在 <U盘>/Android/data/com.c1pro.key/files/ 目录：\n");
        sb.append("       00-先看这个-判定结果.txt   ← 先看这个\n");
        sb.append("       report.json                ← 给 agent 的全量数据\n");
        sb.append("       AGENT-README.txt           ← 接口说明\n\n");
        sb.append("情况 C：连 U 盘都读不到\n");
        sb.append("  → 用手机对着投影画面录像。本界面会自动翻页，走完全部板块后循环。\n");
        sb.append("  → 遥控器：左/右=翻页，菜单键=开关自动翻页，数字键=跳板块。\n\n");
        sb.append("=== 如果 signature 权限为 0 ===\n");
        sb.append("  ① 若「证书」板块显示平台证书匹配 → 请改装 C1ProKey-platform.apk\n");
        sb.append("  ② 若不匹配 → 点「开辅助」按钮，在设置里打开 C1Pro Key 的无障碍服务，\n");
        sb.append("     之后 agent 可用 POST /a11y/click?text=ADB 自动拨被隐藏的开关。\n\n");
        sb.append("=== 判定摘要 ===\n");
        sb.append("  平台 testkey : ").append(v.optBoolean("platformIsAospTestkey")).append('\n');
        sb.append("  OTA testkey  : ").append(v.optBoolean("otaIsAospTestkey")).append('\n');
        sb.append("  permissive   : ").append(v.optBoolean("selinuxPermissive")).append('\n');
        sb.append("  su           : ").append(v.optBoolean("hasSu")).append('\n');
        sb.append("  签名权限     : ").append(v.optInt("signatureGranted")).append('\n');
        return sb.toString();
    }

    // ------------------------------------------------------------ JSON 美化

    private static String pretty(JSONObject o) {
        if (o == null) return "(无)";
        try {
            return o.toString(1);
        } catch (Throwable t) {
            return o.toString();
        }
    }

    private static String prettyArr(JSONArray a) {
        if (a == null) return "(无)";
        try {
            return a.toString(1);
        } catch (Throwable t) {
            return a.toString();
        }
    }

    /** 供外部查询板块名（agent 可读 /help）。 */
    public static List<String> sectionNames() {
        List<String> l = new ArrayList<String>();
        for (String n : NAMES) l.add(n);
        return l;
    }
}

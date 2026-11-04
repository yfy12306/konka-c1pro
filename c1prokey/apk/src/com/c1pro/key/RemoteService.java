package com.c1pro.key;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.IBinder;

import org.json.JSONObject;

import java.util.List;

/**
 * 常驻前台服务：承载 HTTP 服务、UDP 信标、mDNS 注册、周期性报告落盘与 ADB 重试。
 *
 * 全流程自动：开机自启 → 侦察 → 尝试开 ADB → 调优 → 起服务 → 每 30 秒把报告写到所有可写目录
 * （含 U 盘）。人只需要装 APK；之后 agent 通过 UDP 广播自动发现设备。
 */
public class RemoteService extends Service {

    public static volatile RemoteService instance;
    /**
     * 访问令牌。首次启动随机生成并持久化，**只显示在投影仪屏幕上**（概览板块）与 UDP 广播里。
     * 不设默认空令牌：本服务的 /exec、/file、/install、/ota/install 等于设备的完全控制权，
     * 局域网内任何设备都能调是不可接受的（互联网上还有 bot 在扫 5555 这类端口）。
     */
    public static volatile String token = "";

    private HttpServer http;
    private Thread beacon;
    private Thread worker;
    private volatile boolean alive;
    private static final String CHANNEL = "c1prokey";
    private static final int NOTIF_ID = 0xC1B0;
    private static final Object NET_LOCK = new Object();

    /** 读/生成令牌（存 SharedPreferences，重启后不变，agent 只需配对一次）。 */
    public static synchronized String ensureToken(Context ctx) {
        if (token != null && !token.isEmpty()) return token;
        try {
            android.content.SharedPreferences sp =
                    ctx.getSharedPreferences("c1prokey", Context.MODE_PRIVATE);
            String t = sp.getString("token", "");
            if (t.isEmpty()) {
                byte[] b = new byte[9];
                new java.security.SecureRandom().nextBytes(b);
                StringBuilder sb = new StringBuilder();
                for (byte x : b) sb.append(String.format("%02x", x));
                t = sb.toString();
                sp.edit().putString("token", t).apply();
                Report.log("★ 已生成访问令牌（屏幕「概览」板块可见）: " + t);
            }
            token = t;
        } catch (Throwable e) {
            Report.log("[!] 令牌生成失败: " + e);
        }
        return token;
    }

    public static void start(Context ctx) {
        try {
            Intent i = new Intent(ctx, RemoteService.class);
            i.setAction("start");
            if (android.os.Build.VERSION.SDK_INT >= 26) {
                ctx.startForegroundService(i);
            } else {
                ctx.startService(i);
            }
        } catch (Throwable t) {
            Report.log("[!] RemoteService.start 失败: " + t);
        }
    }

    public static void stopSelf_() {
        try {
            if (instance != null) instance.stopSelf();
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        instance = this;
        alive = true;
        makeChannel();
        // startForeground 有 5 秒硬限制：这里绝不做 WifiManager binder 调用、网卡枚举、
        // 权限检查等可能阻塞的事，先用占位文本，起来之后再 update。
        try {
            startForeground(NOTIF_ID, new Notification.Builder(this, CHANNEL)
                    .setContentTitle("C1Pro Key")
                    .setContentText("启动中…")
                    .setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setOngoing(true)
                    .build());
        } catch (Throwable t) {
            try {
                startForeground(NOTIF_ID, new Notification.Builder(this)
                        .setContentTitle("C1Pro Key").setContentText("启动中…")
                        .setSmallIcon(android.R.drawable.ic_menu_manage).build());
            } catch (Throwable ignored) {
            }
        }
        Report.log("★ RemoteService onCreate");
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIF_ID, buildNotification("运行中"));
        if (worker == null || !worker.isAlive()) {
            worker = new Thread(new Runnable() {
                public void run() {
                    pipeline();
                }
            }, "c1key-worker");
            worker.setDaemon(true);
            worker.start();
        }
        return START_STICKY;
    }

    /** 主流程：一次跑完，然后进入周期循环。 */
    private void pipeline() {
        Context ctx = getApplicationContext();
        android.os.PowerManager.WakeLock wl = Ops.holdWakeLock(ctx, 10 * 60 * 1000L);
        try {
            Report.log("========== 自动流程开始 ==========");
            // 1) 侦察
            Recon.run(ctx);
            Ops.refreshCapabilities(ctx);
            // 2) 若有 WRITE_SECURE_SETTINGS：打开辅助服务 + 系统调优
            Ops.enableAccessibility(ctx);
            Ops.tuneForAgent(ctx);
            // 3) 起网络服务（先起服务，agent 就能连上来看侦察结果）
            startNet(ctx);
            // 4) 落盘一次（U 盘出口）
            ReportWriter.writeAll(ctx);
            // 5) 尝试开 ADB
            AdbOpener.runAll(ctx);
            Ops.refreshCapabilities(ctx);
            ReportWriter.writeAll(ctx);
            updateNotification();
            Report.log("========== 自动流程结束，进入周期循环 ==========");

            // 6) 周期循环：报告落盘 + 端口/能力刷新 + ADB 重试
            int adbRetry = 0;
            int tick = 0;
            while (alive) {
                try {
                    Thread.sleep(60000);
                } catch (InterruptedException ie) {
                    return;
                }
                if (!alive) return;
                tick++;
                try {
                    // WakeLock 只有 10 分钟，而周期循环要跑几小时：每轮续一次，
                    // 否则设备 suspend 后落盘与 ADB 重试全部停摆。
                    if (wl != null && !wl.isHeld()) {
                        try { wl.acquire(10 * 60 * 1000L); } catch (Throwable ignored) {}
                    }
                    ReportWriter.writeAll(ctx);
                    org.json.JSONArray listen = new org.json.JSONArray(
                            new java.util.ArrayList<Integer>(Recon.currentListenPorts()));
                    Report.putRoot("listenNow", listen);
                    Ops.refreshCapabilities(ctx);
                    updateNotification();
                    // ADB 没开就每 5 分钟（5 个 tick）再试一轮，最多 12 轮 = 1 小时
                    boolean adbOk = Report.section("adbResult").optBoolean("success", false);
                    if (!adbOk && adbRetry < 12 && tick % 5 == 0) {
                        adbRetry++;
                        Report.log("周期重试开 ADB，第 " + adbRetry + " 轮");
                        AdbOpener.runAll(ctx);
                        ReportWriter.writeAll(ctx);
                    }
                } catch (Throwable t) {
                    Report.log("[!] 周期循环: " + t);
                }
            }
        } catch (Throwable t) {
            Report.log("[!!] pipeline 异常: " + t);
        } finally {
            try {
                if (wl != null && wl.isHeld()) wl.release();
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 起网络服务。必须同步：pipeline() 与 rerun() 并发时，两个线程都看到 http==null
     * 就会起两个 HttpServer，第二个绑定失败后把 App.httpPort 递增到 8788，
     * 而屏幕与 UDP 信标随即广播错误端口（第一个其实还在 8787）。
     */
    private void startNet(Context ctx) {
        synchronized (NET_LOCK) {
            ensureToken(ctx);
            if (http == null || !http.isRunning()) {
                http = new HttpServer(ctx, App.httpPort);
                http.start();
            }
            if (beacon == null || !beacon.isAlive()) {
                beacon = Net.startBeacon(ctx, App.udpPort);
            }
        }
        Net.registerNsd(ctx, App.httpPort);
    }

    private void makeChannel() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm == null) return;
            NotificationChannel ch = new NotificationChannel(CHANNEL, "C1Pro Key",
                    NotificationManager.IMPORTANCE_LOW);
            ch.setDescription("C1Pro Key 远程控制服务");
            ch.setShowBadge(false);
            nm.createNotificationChannel(ch);
        } catch (Throwable t) {
            Report.log("[!] 通知渠道: " + t);
        }
    }

    private Notification buildNotification(String text) {
        try {
            Intent i = new Intent(this, MainActivity.class);
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            PendingIntent pi = PendingIntent.getActivity(this, 0, i,
                    PendingIntent.FLAG_UPDATE_CURRENT);
            String ip = Net.primaryIp(this);
            Notification.Builder b = new Notification.Builder(this, CHANNEL)
                    .setContentTitle("C1Pro Key  " + text)
                    .setContentText(ip + ":" + App.httpPort + "  |  "
                            + Ops.capabilities(this).optString("level"))
                    .setSmallIcon(android.R.drawable.ic_menu_manage)
                    .setContentIntent(pi)
                    .setOngoing(true);
            return b.build();
        } catch (Throwable t) {
            // 极端兜底：不带 channel 的构造（API 26 以下或 channel 创建失败）
            return new Notification.Builder(this)
                    .setContentTitle("C1Pro Key")
                    .setContentText(text)
                    .setSmallIcon(android.R.drawable.ic_menu_manage)
                    .build();
        }
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification("运行中"));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onDestroy() {
        alive = false;
        instance = null;
        try { if (http != null) http.stop(); } catch (Throwable ignored) {}
        try { if (beacon != null) beacon.interrupt(); } catch (Throwable ignored) {}
        Report.log("RemoteService onDestroy");
        super.onDestroy();
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        // 被划掉后尝试自我重启
        Report.log("onTaskRemoved：尝试自我重启");
        try {
            Intent i = new Intent(getApplicationContext(), RemoteService.class);
            i.setAction("restart");
            if (android.os.Build.VERSION.SDK_INT >= 26) startForegroundService(i);
            else startService(i);
        } catch (Throwable ignored) {
        }
        super.onTaskRemoved(rootIntent);
    }

    /** 供 MainActivity 调用：手动触发一轮完整流程。 */
    public void rerun() {
        Thread t = new Thread(new Runnable() {
            public void run() {
                Context ctx = getApplicationContext();
                Recon.run(ctx);
                Ops.enableAccessibility(ctx);
                Ops.tuneForAgent(ctx);
                startNet(ctx);
                AdbOpener.runAll(ctx);
                Ops.refreshCapabilities(ctx);
                List<String> w = ReportWriter.writeAll(ctx);
                Report.log("手动重跑完成，写入 " + w.size() + " 个文件");
            }
        }, "c1key-rerun");
        t.setDaemon(true);
        t.start();
    }
}

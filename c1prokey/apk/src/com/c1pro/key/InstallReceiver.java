package com.c1pro.key;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.HashMap;
import java.util.Map;

/** 接收 PackageInstaller 的安装/卸载结果回调，写进报告供 agent 查询。 */
public class InstallReceiver extends BroadcastReceiver {

    private static final Map<Integer, String> EXPECT = new HashMap<Integer, String>();
    private static final JSONArray RESULTS = new JSONArray();
    private static final int MAX_RESULTS = 200;
    private static final Object LOCK = new Object();

    public static void expect(int sessionId, String apk) {
        synchronized (LOCK) {
            EXPECT.put(sessionId, apk);
            if (EXPECT.size() > 64) EXPECT.clear();   // 别只增不删
        }
    }

    /** 返回快照副本：静态 JSONArray 会被 receiver 线程写、HTTP 线程读，直接暴露会 CME。 */
    public static JSONArray results() {
        synchronized (LOCK) {
            JSONArray copy = new JSONArray();
            for (int i = 0; i < RESULTS.length(); i++) copy.put(RESULTS.opt(i));
            return copy;
        }
    }

    @Override
    public void onReceive(Context ctx, Intent intent) {
        if (intent == null) {
            Report.log("[!] InstallReceiver 收到 null intent");
            return;
        }
        try {
            String action = intent.getAction() == null ? "?" : intent.getAction();
            int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS,
                    PackageInstaller.STATUS_FAILURE);
            String msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            int sessionId = intent.getIntExtra("sessionId", -1);
            String apk;
            synchronized (LOCK) {
                apk = EXPECT.remove(sessionId);
            }
            if (apk == null) apk = intent.getStringExtra("apk");
            if (apk == null) apk = intent.getStringExtra("pkg");

            JSONObject o = new JSONObject();
            Recon.put(o, "action", action);
            Recon.put(o, "sessionId", sessionId);
            Recon.put(o, "target", apk);
            Recon.put(o, "status", status);
            Recon.put(o, "statusText", statusText(status));
            Recon.put(o, "message", msg);
            Recon.put(o, "ts", System.currentTimeMillis());
            synchronized (LOCK) {
                RESULTS.put(o);
                while (RESULTS.length() > MAX_RESULTS) RESULTS.remove(0);
            }
            Report.log("[安装回调] " + action + " session=" + sessionId + " target=" + apk
                    + " status=" + statusText(status) + " msg=" + msg);

            // 需要用户确认时，辅助服务会自动点；这里再补一次日志提示
            if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
                Report.log("→ 等待用户确认安装；若辅助服务已开启会自动点击「安装」");
                Intent show = intent.getParcelableExtra(Intent.EXTRA_INTENT);
                if (show != null) {
                    try {
                        show.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        ctx.startActivity(show);
                        Report.log("→ 已拉起确认界面");
                    } catch (Throwable t) {
                        Report.log("[!] 拉起确认界面失败: " + t);
                    }
                }
            }
            Ops.refreshCapabilities(ctx);
            // 写盘放到后台线程：BroadcastReceiver 主线程有 10 秒上限，别拿它做磁盘 IO
            final Context c2 = ctx.getApplicationContext();
            Thread t = new Thread(new Runnable() {
                public void run() {
                    try {
                        ReportWriter.writeAll(c2);
                    } catch (Throwable ignored) {
                    }
                }
            }, "c1key-install-write");
            t.setDaemon(true);
            t.start();
        } catch (Throwable t) {
            Report.log("[!] InstallReceiver: " + t);
        }
    }

    public static String statusText(int s) {
        switch (s) {
            case PackageInstaller.STATUS_SUCCESS: return "SUCCESS";
            case PackageInstaller.STATUS_PENDING_USER_ACTION: return "PENDING_USER_ACTION";
            case PackageInstaller.STATUS_FAILURE: return "FAILURE";
            case PackageInstaller.STATUS_FAILURE_BLOCKED: return "FAILURE_BLOCKED";
            case PackageInstaller.STATUS_FAILURE_ABORTED: return "FAILURE_ABORTED";
            case PackageInstaller.STATUS_FAILURE_INVALID: return "FAILURE_INVALID";
            case PackageInstaller.STATUS_FAILURE_CONFLICT: return "FAILURE_CONFLICT";
            case PackageInstaller.STATUS_FAILURE_STORAGE: return "FAILURE_STORAGE";
            case PackageInstaller.STATUS_FAILURE_INCOMPATIBLE: return "FAILURE_INCOMPATIBLE";
            default: return "UNKNOWN(" + s + ")";
        }
    }
}

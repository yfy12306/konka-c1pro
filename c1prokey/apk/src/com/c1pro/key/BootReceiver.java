package com.c1pro.key;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * 开机 / U 盘插入 / 自身更新后自动拉起服务。
 * ACTION_MEDIA_MOUNTED 属于 Android 8+ 隐式广播豁免清单，可以在 manifest 里静态注册。
 */
public class BootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(final Context ctx, Intent intent) {
        final String a = (intent == null || intent.getAction() == null) ? "?" : intent.getAction();
        Report.log("BootReceiver 收到广播: " + a);
        final Context app = App.app != null ? App.app : ctx.getApplicationContext();
        // goAsync()：onReceive 返回后进程可能被回收，裸线程会被杀掉，
        // "插 U 盘自动更新报告"就失效了。用 PendingResult 把生命周期延长到写完为止。
        final PendingResult pr = goAsync();
        try {
            RemoteService.start(app);
        } catch (Throwable t) {
            // MEDIA_MOUNTED 不在前台服务的后台启动豁免清单里（只有 BOOT_COMPLETED 在），
            // 应用处于后台时 startForegroundService 会抛 IllegalStateException —— 这是预期的，
            // 此时只写报告，不起服务。
            Report.log("[!] 启动服务失败（后台启动限制？只写报告）: " + t);
        }
        Thread t = new Thread(new Runnable() {
            public void run() {
                try {
                    Thread.sleep(3000);
                    ReportWriter.writeAll(app);
                    Report.logQuiet("广播触发的报告写入完成: " + a);
                } catch (Throwable e) {
                    Report.log("[!] 广播触发写报告失败: " + e);
                } finally {
                    try {
                        pr.finish();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "c1key-boot-write");
        t.setDaemon(true);
        t.start();
    }
}

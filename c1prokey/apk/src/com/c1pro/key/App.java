package com.c1pro.key;

import android.app.Application;
import android.content.Context;

/** 全局上下文与运行状态。 */
public class App extends Application {
    public static Context app;
    public static volatile boolean serviceRunning = false;
    public static volatile int httpPort = 8787;
    public static volatile int udpPort = 8788;
    /** 自动确认弹窗（安装 / 投屏授权 / USB 调试授权）。默认开。 */
    public static volatile boolean autoAccept = true;
    /** 是否已经跑过一轮完整流程（避免 BOOT_COMPLETED 与手动启动重复跑）。 */
    public static volatile boolean ranOnce = false;

    @Override
    public void onCreate() {
        super.onCreate();
        app = getApplicationContext();
        Report.log("App onCreate, uid=" + android.os.Process.myUid()
                + " pid=" + android.os.Process.myPid());
    }
}

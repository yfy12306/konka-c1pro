package com.c1pro.key;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.Looper;
import android.util.DisplayMetrics;
import android.view.Display;
import android.view.Surface;
import android.view.WindowManager;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.Method;
import java.nio.ByteBuffer;

/**
 * 截屏，三级降级：
 *   T1 READ_FRAME_BUFFER + SurfaceControl.screenshot 反射 → 静默截屏，无弹窗
 *   T2 MediaProjection → 需要一次授权弹窗（有辅助服务时自动点"立即开始"）
 *   T3 exec `screencap -p` → app uid 通常被拒，但部分固件可以
 * 返回 PNG 字节；失败时返回 null 并把原因写进 Report。
 */
public final class Media {

    private static MediaProjection projection;
    private static VirtualDisplay vdisplay;
    private static ImageReader reader;
    private static int vw, vh, vdpi;
    private static volatile boolean projectionReady;

    public static boolean projectionReady() {
        return projectionReady;
    }

    public static Intent captureIntent(Context ctx) {
        MediaProjectionManager m = (MediaProjectionManager)
                ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
        return m == null ? null : m.createScreenCaptureIntent();
    }

    @SuppressLint("WrongConstant")
    public static synchronized void initProjection(Context ctx, int resultCode, Intent data) {
        try {
            MediaProjectionManager m = (MediaProjectionManager)
                    ctx.getSystemService(Context.MEDIA_PROJECTION_SERVICE);
            if (m == null) {
                Report.log("[!] MEDIA_PROJECTION_SERVICE 不可用");
                return;
            }
            projection = m.getMediaProjection(resultCode, data);
            if (projection == null) {
                Report.log("[!] getMediaProjection 返回 null");
                return;
            }
            // 注册回调：系统或用户中止投屏后必须把 projectionReady 置回 false，
            // 否则每次截屏都白等 10×200ms 再失败。
            try {
                projection.registerCallback(new MediaProjection.Callback() {
                    @Override
                    public void onStop() {
                        Report.log("[!] MediaProjection 被系统/用户中止");
                        releaseProjection();
                    }
                }, new Handler(Looper.getMainLooper()));
            } catch (Throwable t) {
                Report.log("[!] registerCallback 失败: " + t);
            }
            WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
            Display d = wm.getDefaultDisplay();
            DisplayMetrics dm = new DisplayMetrics();
            d.getRealMetrics(dm);
            int w = dm.widthPixels, h = dm.heightPixels;
            // RK3326 可能只有 1GB RAM：1080p 的 RGBA_8888 图形缓冲单帧就 8MB，
            // maxImages=2 再加两次 Bitmap 拷贝，单次截屏峰值 40MB+ → 压到 1280 宽以内、maxImages=1。
            final int MAXW = 1280;
            if (w > MAXW) {
                float k = (float) MAXW / w;
                h = Math.max(1, (int) (h * k));
                w = MAXW;
            }
            vw = w;
            vh = h;
            vdpi = dm.densityDpi;
            reader = ImageReader.newInstance(vw, vh, android.graphics.PixelFormat.RGBA_8888, 1);
            vdisplay = projection.createVirtualDisplay("c1prokey", vw, vh, vdpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR,
                    reader.getSurface(), null, new Handler(Looper.getMainLooper()));
            projectionReady = true;
            Report.log("MediaProjection 就绪 " + vw + "x" + vh + "@" + vdpi
                    + "（原始 " + dm.widthPixels + "x" + dm.heightPixels + "，已压缩以省内存）");
        } catch (Throwable t) {
            projectionReady = false;
            Report.log("[!] initProjection 失败: " + t);
        }
    }

    public static synchronized void releaseProjection() {
        projectionReady = false;
        try { if (vdisplay != null) vdisplay.release(); } catch (Throwable ignored) {}
        try { if (reader != null) reader.close(); } catch (Throwable ignored) {}
        try { if (projection != null) projection.stop(); } catch (Throwable ignored) {}
        vdisplay = null; reader = null; projection = null;
    }

    /** 主入口：返回 PNG 字节 + 用了哪一级。synchronized 避免并发截屏抢同一个 ImageReader。 */
    public static synchronized Shot screenshot(Context ctx) {
        Shot s = new Shot();
        // T1
        if (Recon.has(ctx, "android.permission.READ_FRAME_BUFFER")) {
            try {
                Bitmap b = surfaceControlShot(ctx);
                if (b != null) {
                    s.png = png(b);
                    s.tier = "T1-SurfaceControl";
                    s.w = b.getWidth();
                    s.h = b.getHeight();
                    b.recycle();
                    if (s.png != null) return s;
                }
            } catch (Throwable t) {
                Report.log("[!] T1 SurfaceControl 失败: " + t);
                s.error = "T1: " + t;
            }
        }
        // T2
        if (projectionReady) {
            try {
                Bitmap b = projectionShot();
                if (b != null) {
                    s.png = png(b);
                    s.tier = "T2-MediaProjection";
                    s.w = b.getWidth();
                    s.h = b.getHeight();
                    b.recycle();
                    if (s.png != null) return s;
                }
            } catch (Throwable t) {
                Report.log("[!] T2 MediaProjection 失败: " + t);
                s.error = "T2: " + t;
            }
        }
        // T3
        try {
            File f = new File(ctx.getCacheDir(), "shot.png");
            // 必须先删旧文件：screencap 被 SELinux 拒时（最常见情形）旧文件还在，
            // 不删就会把上一次的图当成本次结果返回，agent 会误判"画面没变化"。
            if (f.exists()) f.delete();
            Shell.Res r = Shell.sh("screencap -p " + f.getAbsolutePath() + " 2>&1", 20000);
            if (f.exists() && f.length() > 100) {
                byte[] buf = readAllBytes(f);
                if (buf != null && buf.length > 100 && isPng(buf)) {
                    s.png = buf;
                    s.tier = "T3-screencap";
                    return s;
                }
                s.error = (s.error == null ? "" : s.error + " | ")
                        + "T3: 文件不是合法 PNG（" + (buf == null ? -1 : buf.length) + "B）";
            } else {
                s.error = (s.error == null ? "" : s.error + " | ") + "T3: " + r.brief();
            }
        } catch (Throwable t) {
            s.error = (s.error == null ? "" : s.error + " | ") + "T3: " + t;
        }
        if (s.tier == null) s.tier = "none";
        Report.log("[!] 截屏全部失败: " + s.error);
        return s;
    }

    private static boolean isPng(byte[] b) {
        return b != null && b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P'
                && b[2] == 'N' && b[3] == 'G';
    }

    private static byte[] readAllBytes(File f) {
        java.io.FileInputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            java.io.ByteArrayOutputStream bo = new java.io.ByteArrayOutputStream();
            byte[] buf = new byte[65536];
            int n;
            while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
            return bo.toByteArray();
        } catch (Throwable t) {
            return null;
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    public static class Shot {
        public byte[] png;
        public String tier;
        public String error;
        public int w, h;

        public boolean ok() {
            return png != null && png.length > 0;
        }
    }

    /** SurfaceControl.screenshot 的多个签名逐个试（不同 Android 版本签名不同）。 */
    private static Bitmap surfaceControlShot(Context ctx) {
        Class<?> sc;
        try {
            sc = Class.forName("android.view.SurfaceControl");
        } catch (Throwable t) {
            return null;
        }
        // (int,int)
        try {
            Method m = sc.getMethod("screenshot", int.class, int.class);
            Object o = m.invoke(null, displayW(ctx), displayH(ctx));
            if (o instanceof Bitmap) return (Bitmap) o;
        } catch (Throwable ignored) {
        }
        // (Rect,int,int,boolean)
        try {
            Method m = sc.getMethod("screenshot", Rect.class, int.class, int.class, boolean.class);
            int w = displayW(ctx), h = displayH(ctx);
            Object o = m.invoke(null, new Rect(0, 0, w, h), w, h, false);
            if (o instanceof Bitmap) return (Bitmap) o;
        } catch (Throwable ignored) {
        }
        // (IBinder, Rect, int, int, boolean, boolean)  —— 需要 display token
        try {
            Method getTok = sc.getMethod("getInternalDisplayToken");
            Object tok = getTok.invoke(null);
            Method m = sc.getMethod("screenshot", android.os.IBinder.class, Rect.class,
                    int.class, int.class, boolean.class, boolean.class);
            int w = displayW(ctx), h = displayH(ctx);
            Object o = m.invoke(null, tok, new Rect(0, 0, w, h), w, h, false, false);
            if (o instanceof Bitmap) return (Bitmap) o;
        } catch (Throwable ignored) {
        }
        return null;
    }

    private static Bitmap projectionShot() throws Exception {
        // 取本地引用：releaseProjection() 是 synchronized 的，但本方法在 screenshot() 的
        // 锁内被调用，仍要避免两次读字段之间被置 null。
        final ImageReader rd = reader;
        if (rd == null) return null;
        Image img = null;
        try {
            // acquireLatestImage 会丢弃旧帧只留最新一帧，因此不需要预先 drain。
            // 静止画面可能短时间内没有新帧 → 重试最多 ~2 秒。
            for (int i = 0; i < 10; i++) {
                img = rd.acquireLatestImage();
                if (img != null) break;
                Thread.sleep(200);
            }
            if (img == null) {
                Report.log("[!] MediaProjection 取不到帧（画面静止或 VirtualDisplay 未产出）");
                return null;
            }
            Image.Plane[] planes = img.getPlanes();
            if (planes.length == 0) return null;
            ByteBuffer buf = planes[0].getBuffer();
            int pixelStride = planes[0].getPixelStride();
            int rowStride = planes[0].getRowStride();
            if (pixelStride <= 0) pixelStride = 4;
            int rowPadding = rowStride - pixelStride * img.getWidth();
            if (rowPadding < 0) rowPadding = 0;
            Bitmap bmp = Bitmap.createBitmap(img.getWidth() + rowPadding / pixelStride,
                    img.getHeight(), Bitmap.Config.ARGB_8888);
            bmp.copyPixelsFromBuffer(buf);
            if (rowPadding == 0) return bmp;
            Bitmap cropped = Bitmap.createBitmap(bmp, 0, 0, img.getWidth(), img.getHeight());
            bmp.recycle();
            return cropped;
        } finally {
            if (img != null) try { img.close(); } catch (Throwable ignored) {}
        }
    }

    private static int displayW(Context ctx) {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm.widthPixels;
    }

    private static int displayH(Context ctx) {
        WindowManager wm = (WindowManager) ctx.getSystemService(Context.WINDOW_SERVICE);
        DisplayMetrics dm = new DisplayMetrics();
        wm.getDefaultDisplay().getRealMetrics(dm);
        return dm.heightPixels;
    }

    public static byte[] png(Bitmap b) {
        try {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            b.compress(Bitmap.CompressFormat.PNG, 100, out);
            return out.toByteArray();
        } catch (Throwable t) {
            Report.log("[!] png compress: " + t);
            return null;
        }
    }

    /** 存到所有可写外部目录，方便用 U 盘取走。 */
    public static String savePng(Context ctx, byte[] data, String name) {
        StringBuilder sb = new StringBuilder();
        for (File dir : ReportWriter.writableDirs(ctx)) {
            try {
                File f = new File(dir, name);
                FileOutputStream fo = new FileOutputStream(f);
                fo.write(data);
                fo.close();
                sb.append(f.getAbsolutePath()).append(" (").append(data.length).append("B) ");
            } catch (Throwable t) {
                sb.append("[fail ").append(dir).append(": ").append(t).append("] ");
            }
        }
        Report.log("截屏已保存: " + sb);
        return sb.toString();
    }

    /** 供 Surface 引用（避免未用 import）。 */
    public static Surface readerSurface() {
        return reader == null ? null : reader.getSurface();
    }
}

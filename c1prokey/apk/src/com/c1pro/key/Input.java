package com.c1pro.key;

import android.content.Context;
import android.hardware.input.InputManager;
import android.os.SystemClock;
import android.view.InputEvent;
import android.view.KeyEvent;
import android.view.MotionEvent;

import org.json.JSONObject;

import java.lang.reflect.Method;

/**
 * 输入注入，三级降级：
 *   T1 INJECT_EVENTS（平台签名）→ Instrumentation / InputManager.injectInputEvent，真·跨应用注入
 *   T2 AccessibilityService.dispatchGesture → 无需任何签名权限，但只能注入手势（点击/滑动），
 *      按键靠 performGlobalAction（HOME/BACK/RECENTS）与 KEYCODE 有限支持
 *   T3 exec `input keyevent/tap/swipe/text` → 以 app uid 运行，多数固件会因权限被拒，但值得一试
 * 每次调用都返回"用了哪一级 + 是否成功"，agent 可据此判断当前控制力。
 */
public final class Input {

    private static android.app.Instrumentation inst = new android.app.Instrumentation();
    private static Method injectMethod;
    private static boolean injectTried;

    public static JSONObject key(Context ctx, int keyCode) {
        JSONObject o = new JSONObject();
        Recon.put(o, "keyCode", keyCode);
        // T1
        if (Recon.has(ctx, "android.permission.INJECT_EVENTS")) {
            try {
                long now = SystemClock.uptimeMillis();
                KeyEvent down = new KeyEvent(now, now, KeyEvent.ACTION_DOWN, keyCode, 0);
                KeyEvent up = new KeyEvent(now, now + 30, KeyEvent.ACTION_UP, keyCode, 0);
                // down/up 必须成对注入，否则目标应用会认为按键一直被按住
                boolean a = injectViaInputManager(down);
                boolean b = injectViaInputManager(up);
                if (a && b) {
                    Recon.put(o, "tier", "T1-InputManager");
                    Recon.put(o, "ok", true);
                    return o;
                }
                Recon.put(o, "t1Partial", "down=" + a + " up=" + b);
            } catch (Throwable t) {
                Recon.put(o, "t1Error", String.valueOf(t));
            }
            try {
                final int kc = keyCode;
                final boolean[] done = {false};
                final String[] err = {""};
                Thread t = new Thread(new Runnable() {
                    public void run() {
                        try {
                            inst.sendKeyDownUpSync(kc);
                            done[0] = true;
                        } catch (Throwable e) {
                            err[0] = String.valueOf(e);
                            Report.log("[!] Instrumentation.sendKeyDownUpSync: " + e);
                        }
                    }
                }, "c1key-key");
                t.setDaemon(true);
                t.start();
                t.join(2000);
                // 不能无条件报成功：子线程里的 SecurityException 必须如实上报，
                // 否则 agent 会以为按键生效了而继续往下走。
                Recon.put(o, "tier", "T1-Instrumentation");
                Recon.put(o, "ok", done[0]);
                if (!done[0]) Recon.put(o, "error", err[0].isEmpty() ? "timeout/未完成" : err[0]);
                if (done[0]) return o;
            } catch (Throwable t) {
                Recon.put(o, "t1bError", String.valueOf(t));
            }
        }
        // T2
        if (KeyAccessibility.instance != null) {
            String g = globalActionForKey(keyCode);
            if (g != null) {
                boolean ok = KeyAccessibility.instance.doGlobalAction(keyCode);
                Recon.put(o, "tier", "T2-globalAction:" + g);
                Recon.put(o, "ok", ok);
                if (ok) return o;
            }
        }
        // T3
        Shell.Res r = Shell.sh("input keyevent " + keyCode + " 2>&1");
        Recon.put(o, "tier", "T3-exec");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "exec", r.brief());
        return o;
    }

    private static String globalActionForKey(int keyCode) {
        switch (keyCode) {
            case KeyEvent.KEYCODE_HOME: return "GLOBAL_ACTION_HOME";
            case KeyEvent.KEYCODE_BACK: return "GLOBAL_ACTION_BACK";
            case KeyEvent.KEYCODE_APP_SWITCH: return "GLOBAL_ACTION_RECENTS";
            case KeyEvent.KEYCODE_VOLUME_UP: return "volume";
            case KeyEvent.KEYCODE_VOLUME_DOWN: return "volume";
            default: return null;
        }
    }

    public static JSONObject tap(Context ctx, float x, float y) {
        JSONObject o = new JSONObject();
        Recon.put(o, "x", x);
        Recon.put(o, "y", y);
        if (Recon.has(ctx, "android.permission.INJECT_EVENTS")) {
            try {
                long now = SystemClock.uptimeMillis();
                // 必须 setSource(SOURCE_TOUCHSCREEN)：不设的话 InputDispatcher 可能直接丢弃，
                // 而返回值又被当成成功，表现为"点了但没反应"。
                MotionEvent down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
                down.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                MotionEvent up = MotionEvent.obtain(now, now + 40, MotionEvent.ACTION_UP, x, y, 0);
                up.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                boolean a = injectViaInputManager(down);
                boolean b = injectViaInputManager(up);
                down.recycle();
                up.recycle();
                Recon.put(o, "tier", "T1-InputManager");
                Recon.put(o, "ok", a && b);
                if (a && b) return o;
                Recon.put(o, "t1Detail", "down=" + a + " up=" + b);
            } catch (Throwable t) {
                Recon.put(o, "t1Error", String.valueOf(t));
            }
        }
        if (KeyAccessibility.instance != null) {
            boolean ok = KeyAccessibility.instance.click(x, y);
            Recon.put(o, "tier", "T2-gesture");
            Recon.put(o, "ok", ok);
            if (ok) return o;
        }
        Shell.Res r = Shell.sh("input tap " + (int) x + " " + (int) y + " 2>&1");
        Recon.put(o, "tier", "T3-exec");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "exec", r.brief());
        return o;
    }

    public static JSONObject swipe(Context ctx, float x1, float y1, float x2, float y2, long ms) {
        JSONObject o = new JSONObject();
        Recon.put(o, "from", x1 + "," + y1);
        Recon.put(o, "to", x2 + "," + y2);
        Recon.put(o, "ms", ms);
        if (KeyAccessibility.instance != null) {
            boolean ok = KeyAccessibility.instance.swipe(x1, y1, x2, y2, ms);
            Recon.put(o, "tier", "T2-gesture");
            Recon.put(o, "ok", ok);
            if (ok) return o;
        }
        if (Recon.has(ctx, "android.permission.INJECT_EVENTS")) {
            boolean sentUp = false;
            try {
                long now = SystemClock.uptimeMillis();
                int steps = 20;
                boolean all = true;
                for (int i = 0; i <= steps; i++) {
                    float fx = x1 + (x2 - x1) * i / steps;
                    float fy = y1 + (y2 - y1) * i / steps;
                    int action = (i == 0) ? MotionEvent.ACTION_DOWN
                            : (i == steps ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE);
                    MotionEvent e = MotionEvent.obtain(now, now + ms * i / steps, action, fx, fy, 0);
                    e.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                    boolean r = injectViaInputManager(e);
                    e.recycle();
                    if (i == steps) sentUp = r;
                    if (!r) all = false;
                    Thread.sleep(Math.max(1, ms / steps));
                }
                Recon.put(o, "tier", "T1-InputManager");
                Recon.put(o, "ok", all && sentUp);
                if (all && sentUp) return o;
                Recon.put(o, "t1Detail", "部分事件注入失败 all=" + all + " up=" + sentUp);
            } catch (Throwable t) {
                Recon.put(o, "t1Error", String.valueOf(t));
            } finally {
                // 中途异常/中断时只发了 DOWN 没发 UP，目标应用会认为手指一直按着 → 补一个 CANCEL
                if (!sentUp) {
                    try {
                        MotionEvent c = MotionEvent.obtain(SystemClock.uptimeMillis(),
                                SystemClock.uptimeMillis(), MotionEvent.ACTION_CANCEL, x2, y2, 0);
                        c.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                        injectViaInputManager(c);
                        c.recycle();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }
        Shell.Res r = Shell.sh("input swipe " + (int) x1 + " " + (int) y1 + " "
                + (int) x2 + " " + (int) y2 + " " + ms + " 2>&1");
        Recon.put(o, "tier", "T3-exec");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "exec", r.brief());
        return o;
    }

    public static JSONObject text(Context ctx, String s) {
        JSONObject o = new JSONObject();
        Recon.put(o, "text", s);
        if (KeyAccessibility.instance != null && KeyAccessibility.instance.inputText(s)) {
            Recon.put(o, "tier", "T2-a11y-setText");
            Recon.put(o, "ok", true);
            return o;
        }
        Shell.Res r = Shell.sh("input text '" + s.replace("'", "'\\''") + "' 2>&1");
        Recon.put(o, "tier", "T3-exec");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "exec", r.brief());
        return o;
    }

    /** 反射 InputManager.injectInputEvent（隐藏 API，Android 9 上通常仍可调用）。 */
    private static synchronized boolean injectViaInputManager(InputEvent ev) {
        try {
            if (!injectTried) {
                injectTried = true;
                Class<?> c = InputManager.class;
                Method getInstance = c.getMethod("getInstance");
                getInstance.setAccessible(true);
                Object mgr = getInstance.invoke(null);
                injectMethod = mgr.getClass().getMethod("injectInputEvent", InputEvent.class, int.class);
                injectMethod.setAccessible(true);
                Report.log("InputManager.injectInputEvent 反射成功");
            }
            if (injectMethod == null) return false;
            Class<?> c = InputManager.class;
            Method getInstance = c.getMethod("getInstance");
            getInstance.setAccessible(true);
            Object mgr = getInstance.invoke(null);
            Object res = injectMethod.invoke(mgr, ev, 0);
            return res instanceof Boolean ? (Boolean) res : true;
        } catch (Throwable t) {
            Report.log("[!] injectInputEvent 反射失败: " + t);
            injectMethod = null;
            return false;
        }
    }

    /** 常用键码表，方便 agent 用名字而不是数字。 */
    public static int keyCodeByName(String name) {
        if (name == null) return -1;
        String n = name.trim().toUpperCase();
        if (n.matches("\\d+")) {
            try {
                int v = Integer.parseInt(n);
                // 键码是 0..288 左右；超出范围或溢出都当非法，避免 ?code=99999999999 抛到路由层变 500
                return (v >= 0 && v <= 1024) ? v : -1;
            } catch (Throwable t) {
                return -1;
            }
        }
        if (n.startsWith("KEYCODE_")) n = n.substring("KEYCODE_".length());
        try {
            java.lang.reflect.Field f = KeyEvent.class.getField("KEYCODE_" + n);
            return f.getInt(null);
        } catch (Throwable t) {
            return -1;
        }
    }
}

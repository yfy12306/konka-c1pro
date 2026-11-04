package com.c1pro.key;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.Rect;
import android.os.Bundle;
import android.view.accessibility.AccessibilityEvent;
import android.view.accessibility.AccessibilityNodeInfo;

import java.util.ArrayList;
import java.util.List;

/**
 * 辅助服务：L0 层的核心。承担四件事
 *  1) 自动确认系统弹窗（安装确认、投屏授权、USB 调试 RSA 授权）——让"人只负责安装"成立
 *  2) 在没有 INJECT_EVENTS 时提供点击/滑动手势注入
 *  3) 按文本查找并点击节点（用于自动拨被隐藏的 ADB 开关）
 *  4) 全局动作（HOME/BACK/RECENTS）
 *
 * 安全设计：自动点击只认**白名单**文本；一旦当前窗口出现危险词
 * （恢复出厂/清除数据/格式化/卸载/wipe/erase/format）就**立即停手**，避免误触毁机。
 */
public class KeyAccessibility extends AccessibilityService {

    public static volatile KeyAccessibility instance;

    /**
     * 自动确认白名单。
     * 长词（中文>2字 / 英文>4字）用 contains 匹配；短词一律用 equals —— 否则
     * "是否立即升级？[确定][取消]" 这类弹窗里的"确定"会被子串命中，
     * 无人值守时等于自动点了 OTA 升级。
     */
    private static final String[] ACCEPT_EXACT = {
            "允许", "确定", "确认", "同意", "继续", "安装", "开始", "好", "是", "知道了", "下一步", "完成",
            "allow", "ok", "okay", "yes", "install", "continue", "accept", "grant", "done", "next"
    };
    private static final String[] ACCEPT_CONTAINS = {
            "一律允许", "始终允许", "总是允许", "允许访问", "立即开始", "开始录制", "立即安装",
            "always allow", "start now", "start recording", "allow access", "install anyway"
    };
    /**
     * 危险词：当前窗口里出现任何一个就**立即停手**。
     * 必须覆盖"升级/更新"——无人值守时自动点掉 OTA 升级弹窗是不可接受的。
     */
    private static final String[] DANGER = {
            "恢复出厂", "出厂设置", "清除数据", "清除缓存", "清空", "格式化", "删除全部", "卸载",
            "刷机", "升级", "更新系统", "系统更新", "重启",
            "wipe", "erase", "format", "factory reset", "delete all", "uninstall", "reset",
            "update", "upgrade", "ota", "reboot", "clear cache", "clear data"
    };
    /** 自动点击的开关（agent 可远程关）。 */
    public static volatile boolean autoClick = true;
    public static volatile long lastScan = 0;
    public static volatile long lastAutoClick = 0;

    @Override
    protected void onServiceConnected() {
        super.onServiceConnected();
        instance = this;
        Report.log("★ 辅助服务已连接（L0 能力就绪：手势注入 + 自动确认弹窗）");
        Ops.refreshCapabilities(this);
    }

    @Override
    public void onDestroy() {
        instance = null;
        Report.log("[!] 辅助服务已销毁");
        super.onDestroy();
    }

    @Override
    public void onInterrupt() {
    }

    @Override
    public void onAccessibilityEvent(AccessibilityEvent event) {
        if (!autoClick || !App.autoAccept || event == null) return;
        // 按事件时间节流（与是否点成功无关）：没有可点按钮时也不能每个事件都全树递归两遍，
        // getChild() 是 binder 调用，1GB 设备上会把整机 UI 拖慢。
        long now = System.currentTimeMillis();
        if (now - lastScan < 700) return;
        lastScan = now;
        try {
            String pkg = event.getPackageName() == null ? "" : event.getPackageName().toString();
            if (pkg.equals(getPackageName())) return;
            int type = event.getEventType();
            if (type != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED
                    && type != AccessibilityEvent.TYPE_WINDOW_CONTENT_CHANGED) return;
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return;
            try {
                if (containsDanger(root)) {
                    Report.log("[安全] 当前窗口含危险词，跳过自动点击: " + pkg);
                    return;
                }
                AccessibilityNodeInfo target = findAcceptButton(root);
                if (target != null) {
                    String txt = textOf(target);
                    if (clickNode(target)) {
                        lastAutoClick = System.currentTimeMillis();
                        Report.log("[自动确认] " + pkg + " → 点击「" + txt + "」");
                    }
                    // 不 recycle target：它是 root 的后代，下面统一 recycle root
                }
            } finally {
                root.recycle();
            }
        } catch (Throwable t) {
            // 辅助服务里绝不能抛异常，否则系统会关掉它
        }
    }

    private boolean containsDanger(AccessibilityNodeInfo node) {
        if (node == null) return false;
        String t = textOf(node).toLowerCase();
        for (String d : DANGER) if (t.contains(d.toLowerCase())) return true;
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            // 不回收：节点是池化对象，回收后祖先链上的引用会失效；1.2 秒节流下不回收无压力
            if (containsDanger(c)) return true;
        }
        return false;
    }

    /**
     * 找白名单确认按钮。
     * 注意：**命中路径上的节点一律不 recycle** —— 返回的节点是 root 的后代，
     * recycle 任何祖先都会让它失效，导致 performAction 静默失败。
     */
    private AccessibilityNodeInfo findAcceptButton(AccessibilityNodeInfo node) {
        if (node == null) return null;
        String t = textOf(node).trim().toLowerCase();
        if (node.isClickable() && !t.isEmpty() && t.length() <= 24) {
            for (String a : ACCEPT_EXACT) {
                if (t.equals(a.toLowerCase())) return node;
            }
            for (String a : ACCEPT_CONTAINS) {
                if (t.contains(a.toLowerCase())) return node;
            }
        }
        for (int i = 0; i < node.getChildCount(); i++) {
            AccessibilityNodeInfo c = node.getChild(i);
            if (c == null) continue;
            AccessibilityNodeInfo r = findAcceptButton(c);
            if (r != null) return r;   // 命中：不回收 c（它是 r 的祖先）
        }
        return null;
    }

    public static String textOf(AccessibilityNodeInfo n) {
        StringBuilder sb = new StringBuilder();
        try {
            if (n.getText() != null) sb.append(n.getText());
            if (n.getContentDescription() != null) {
                if (sb.length() > 0) sb.append(' ');
                sb.append(n.getContentDescription());
            }
            if (sb.length() == 0 && n.getViewIdResourceName() != null) {
                sb.append(n.getViewIdResourceName());
            }
        } catch (Throwable ignored) {
        }
        return sb.toString();
    }

    private boolean clickNode(AccessibilityNodeInfo n) {
        try {
            if (n.isClickable()) return n.performAction(AccessibilityNodeInfo.ACTION_CLICK);
            // 不可点击就点它的中心坐标
            Rect r = new Rect();
            n.getBoundsInScreen(r);
            return click(r.centerX(), r.centerY());
        } catch (Throwable t) {
            return false;
        }
    }

    // ------------------------------------------------------------ 手势注入

    public boolean click(float x, float y) {
        try {
            Path p = new Path();
            p.moveTo(x, y);
            GestureDescription.StrokeDescription s =
                    new GestureDescription.StrokeDescription(p, 0, 60);
            GestureDescription g = new GestureDescription.Builder().addStroke(s).build();
            return dispatchGesture(g, null, null);
        } catch (Throwable t) {
            Report.log("[!] a11y click: " + t);
            return false;
        }
    }

    public boolean swipe(float x1, float y1, float x2, float y2, long ms) {
        try {
            Path p = new Path();
            p.moveTo(x1, y1);
            p.lineTo(x2, y2);
            GestureDescription.StrokeDescription s = new GestureDescription.StrokeDescription(
                    p, 0, Math.max(60, ms));
            GestureDescription g = new GestureDescription.Builder().addStroke(s).build();
            return dispatchGesture(g, null, null);
        } catch (Throwable t) {
            Report.log("[!] a11y swipe: " + t);
            return false;
        }
    }

    public boolean doGlobalAction(int keyCode) {
        try {
            switch (keyCode) {
                case android.view.KeyEvent.KEYCODE_HOME:
                    return performGlobalAction(GLOBAL_ACTION_HOME);
                case android.view.KeyEvent.KEYCODE_BACK:
                    return performGlobalAction(GLOBAL_ACTION_BACK);
                case android.view.KeyEvent.KEYCODE_APP_SWITCH:
                    return performGlobalAction(GLOBAL_ACTION_RECENTS);
                case android.view.KeyEvent.KEYCODE_VOLUME_UP:
                    return adjustVolume(true);
                case android.view.KeyEvent.KEYCODE_VOLUME_DOWN:
                    return adjustVolume(false);
                default:
                    return false;
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /** 音量：GLOBAL_ACTION_VOLUME_* 在部分 API 级别不存在，直接走 AudioManager 最稳。 */
    private boolean adjustVolume(boolean up) {
        try {
            android.media.AudioManager am = (android.media.AudioManager)
                    getSystemService(android.content.Context.AUDIO_SERVICE);
            if (am == null) return false;
            am.adjustStreamVolume(android.media.AudioManager.STREAM_MUSIC,
                    up ? android.media.AudioManager.ADJUST_RAISE
                            : android.media.AudioManager.ADJUST_LOWER,
                    android.media.AudioManager.FLAG_SHOW_UI);
            return true;
        } catch (Throwable t) {
            return false;
        }
    }

    /** 往当前焦点输入框写文本（比逐字符注入可靠）。 */
    public boolean inputText(String s) {
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return false;
            try {
                AccessibilityNodeInfo focus = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT);
                if (focus == null) return false;
                Bundle b = new Bundle();
                b.putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, s);
                return focus.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, b);
            } finally {
                root.recycle();
            }
        } catch (Throwable t) {
            return false;
        }
    }

    /**
     * 按文本查找并点击 —— 用于自动拨被隐藏的 ADB 开关。
     *
     * @param all 为 false 时只点第一个命中（默认）。关键词如 "ADB"/"允许" 常常多处命中，
     *            全点一遍会把多个开关一起拨动，状态不可预测。
     * @param requireSwitch 为 true 时只点 checkable 的节点（真正的开关），
     *                      判断必须用**原始命中节点**，不能用替换后的可点击祖先。
     */
    public int clickByText(String keyword, boolean requireSwitch, boolean all) {
        int n = 0;
        List<AccessibilityNodeInfo> hits = null;
        AccessibilityNodeInfo root = null;
        try {
            root = getRootInActiveWindow();
            if (root == null) return 0;
            hits = root.findAccessibilityNodeInfosByText(keyword);
            if (hits == null || hits.isEmpty()) return 0;
            for (AccessibilityNodeInfo h : hits) {
                if (h == null) continue;
                String t = textOf(h);
                boolean hitCheckable = h.isCheckable();
                Report.log("[clickByText] 命中「" + t + "」 clickable=" + h.isClickable()
                        + " checkable=" + hitCheckable);
                if (requireSwitch && !hitCheckable) {
                    Report.log("[clickByText] 跳过（不是开关）: " + t);
                    continue;
                }
                AccessibilityNodeInfo target = h;
                // 开关的可点击容器往往是命中节点的祖先
                if (!target.isClickable()) {
                    AccessibilityNodeInfo p = target.getParent();
                    int up = 0;
                    while (p != null && !p.isClickable() && up < 4) {
                        AccessibilityNodeInfo pp = p.getParent();
                        p.recycle();
                        p = pp;
                        up++;
                    }
                    if (p != null && p.isClickable()) target = p;
                }
                boolean done = target.performAction(AccessibilityNodeInfo.ACTION_CLICK);
                if (!done) {
                    Rect r = new Rect();
                    target.getBoundsInScreen(r);
                    done = click(r.centerX(), r.centerY());
                }
                if (done) n++;
                if (!all) break;      // 默认只点第一个
            }
        } catch (Throwable t) {
            Report.log("[!] clickByText: " + t);
        } finally {
            if (hits != null) for (AccessibilityNodeInfo h : hits) {
                try { if (h != null) h.recycle(); } catch (Throwable ignored) {}
            }
            if (root != null) try { root.recycle(); } catch (Throwable ignored) {}
        }
        return n;
    }

    /** 兼容旧签名：只点第一个命中。 */
    public int clickByText(String keyword, boolean requireSwitch) {
        return clickByText(keyword, requireSwitch, false);
    }

    /** 把当前窗口的完整节点树 dump 成文本 —— agent 用它"看"界面，比截屏更精确。 */
    public String dumpWindow(int maxNodes) {
        StringBuilder sb = new StringBuilder();
        try {
            AccessibilityNodeInfo root = getRootInActiveWindow();
            if (root == null) return "[无活动窗口]";
            int[] count = {0};
            dumpNode(root, 0, sb, count, maxNodes);
            root.recycle();
        } catch (Throwable t) {
            sb.append("[dump error: ").append(t).append(']');
        }
        return sb.toString();
    }

    private void dumpNode(AccessibilityNodeInfo n, int depth, StringBuilder sb,
                          int[] count, int max) {
        if (n == null || count[0]++ > max) return;
        for (int i = 0; i < depth; i++) sb.append("  ");
        Rect r = new Rect();
        try {
            n.getBoundsInScreen(r);
        } catch (Throwable ignored) {
        }
        sb.append(n.getClassName()).append(" id=").append(n.getViewIdResourceName())
                .append(" text='").append(textOf(n)).append('\'')
                .append(" click=").append(n.isClickable())
                .append(" check=").append(n.isCheckable())
                .append(" checked=").append(n.isChecked())
                .append(" en=").append(n.isEnabled())
                .append(" bounds=").append(r.toShortString())
                .append('\n');
        List<AccessibilityNodeInfo> kids = new ArrayList<AccessibilityNodeInfo>();
        for (int i = 0; i < n.getChildCount(); i++) {
            AccessibilityNodeInfo c = n.getChild(i);
            if (c != null) kids.add(c);
        }
        for (AccessibilityNodeInfo c : kids) {
            dumpNode(c, depth + 1, sb, count, max);
            c.recycle();
        }
    }

    /** 列出所有窗口（多窗口/弹窗场景）。 */
    public String dumpWindows() {
        StringBuilder sb = new StringBuilder();
        try {
            List<android.view.accessibility.AccessibilityWindowInfo> ws = getWindows();
            if (ws == null) return "[getWindows 返回 null]";
            for (android.view.accessibility.AccessibilityWindowInfo w : ws) {
                sb.append("window type=").append(w.getType()).append(" id=").append(w.getId())
                        .append(" active=").append(w.isActive()).append(" focused=").append(w.isFocused())
                        .append(" title=").append(w.getTitle()).append('\n');
            }
        } catch (Throwable t) {
            sb.append("[dumpWindows error: ").append(t).append(']');
        }
        return sb.toString();
    }
}

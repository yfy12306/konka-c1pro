package com.c1pro.key;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;

/**
 * 全局报告与日志。所有侦察结果写进 {@link #data}（JSON），所有过程写进环形日志。
 * 三条出口：屏幕大字 / 写回 U 盘 / HTTP+UDP 广播，全部读这里。
 */
public final class Report {
    public static final String TAG = "C1ProKey";
    public static final JSONObject data = new JSONObject();

    private static final List<String> LOG = new ArrayList<String>();
    private static final int MAXLOG = 6000;
    private static final SimpleDateFormat TS = new SimpleDateFormat("HH:mm:ss", Locale.US);

    public interface Sink {
        void onLine(String line);
    }

    public static volatile Sink sink;

    static {
        try {
            data.put("app", "C1ProKey");
            data.put("appVersion", "1.0");
            data.put("generatedAt", System.currentTimeMillis());
        } catch (Throwable ignored) {
        }
    }

    public static synchronized void log(String s) {
        if (s == null) s = "null";
        String line = TS.format(new Date()) + "  " + s;
        LOG.add(line);
        while (LOG.size() > MAXLOG) LOG.remove(0);
        Log.i(TAG, s);
        Sink k = sink;
        if (k != null) {
            try {
                k.onLine(line);
            } catch (Throwable ignored) {
            }
        }
    }

    /**
     * 只进日志、不触发 sink 的写入。
     * 用于"写盘完成"这类由周期任务自己产生的日志：走 log() 会把界面标脏，
     * 界面重渲染又可能产生新日志，形成自激循环。
     */
    public static synchronized void logQuiet(String s) {
        if (s == null) s = "null";
        LOG.add(TS.format(new Date()) + "  " + s);
        while (LOG.size() > MAXLOG) LOG.remove(0);
        Log.i(TAG, s);
    }

    public static synchronized String logText() {
        StringBuilder sb = new StringBuilder();
        for (String l : LOG) sb.append(l).append('\n');
        return sb.toString();
    }

    public static synchronized JSONArray logJson() {
        JSONArray a = new JSONArray();
        for (String l : LOG) a.put(l);
        return a;
    }

    public static synchronized JSONObject section(String name) {
        JSONObject o = data.optJSONObject(name);
        if (o == null) {
            o = new JSONObject();
            try {
                data.put(name, o);
            } catch (Throwable ignored) {
            }
        }
        return o;
    }

    public static synchronized void put(String section, String key, Object val) {
        try {
            section(section).put(key, val);
        } catch (Throwable t) {
            log("put fail " + section + "/" + key + ": " + t);
        }
    }

    /** 写顶层字段。必须走这里而不是直接 Report.data.put()——JSONObject 非线程安全。 */
    public static synchronized void putRoot(String key, Object val) {
        try {
            data.put(key, val);
        } catch (Throwable t) {
            log("putRoot fail " + key + ": " + t);
        }
    }

    public static synchronized String json() {
        try {
            return data.toString(1);
        } catch (Throwable t) {
            return data.toString();
        }
    }

    /** 只取日志尾部 n 行（屏幕显示用，避免每 2 秒拼 6000 行）。 */
    public static synchronized String logTail(int n) {
        int from = Math.max(0, LOG.size() - n);
        StringBuilder sb = new StringBuilder();
        for (int i = from; i < LOG.size(); i++) sb.append(LOG.get(i)).append('\n');
        if (from > 0) sb.insert(0, "(前面还有 " + from + " 行，见 report-log.txt 或 GET /log)\n");
        return sb.toString();
    }
}

package com.c1pro.key;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStream;
import java.lang.reflect.Method;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 命令执行与文件/属性读取。
 *
 * 两个必须记住的坑（都踩过）：
 *  1) procfs / sysfs 文件的 st_size 是 0，**绝不能**用 File.length() 定缓冲区大小，
 *     否则 /proc/net/tcp、/proc/mounts、/proc/cpuinfo 只会读到 1 个字节。
 *     → 一律固定 8KB 缓冲循环读到 EOF。
 *  2) 先在调用线程 readAll(stdout) 再 waitFor(timeout) 的话，超时形同虚设：
 *     进程不退出且不关 stdout 就永远走不到 waitFor（需要弹窗授权的 su 就是这样）。
 *     → stdout / stderr 各放一个线程读，调用线程只 waitFor + destroyForcibly。
 */
public final class Shell {

    public static class Res {
        public int exit = -1;
        public String out = "";
        public String err = "";
        public boolean ran = false;
        public boolean timedOut = false;

        public boolean ok() {
            return exit == 0;
        }

        public String brief() {
            StringBuilder sb = new StringBuilder();
            sb.append("exit=").append(exit);
            if (timedOut) sb.append(" TIMEOUT");
            if (!out.isEmpty()) sb.append(" out=").append(trunc(out, 400));
            if (!err.isEmpty()) sb.append(" err=").append(trunc(err, 300));
            return sb.toString();
        }
    }

    public static String trunc(String s, int n) {
        if (s == null) return "";
        s = s.trim();
        return s.length() <= n ? s : s.substring(0, n) + "…(" + s.length() + ")";
    }

    /** 执行命令；stdout/stderr 各一个线程读，调用线程只负责超时与杀进程。 */
    public static Res run(String[] cmd, long timeoutMs) {
        final Res r = new Res();
        Process p = null;
        try {
            ProcessBuilder pb = new ProcessBuilder(cmd);
            pb.redirectErrorStream(false);
            p = pb.start();
            final Process fp = p;
            final StringBuilder so = new StringBuilder();
            final StringBuilder se = new StringBuilder();
            final int cap = 4 * 1024 * 1024;      // 单条命令输出上限 4MB，防 OOM
            Thread to = reader(fp.getInputStream(), so, cap);
            Thread te = reader(fp.getErrorStream(), se, cap);
            boolean done = p.waitFor(timeoutMs, TimeUnit.MILLISECONDS);
            if (!done) {
                r.timedOut = true;
                try {
                    p.destroyForcibly();
                } catch (Throwable ignored) {
                }
                to.join(800);
                te.join(800);
                r.out = so.toString();
                r.err = se + " [TIMEOUT after " + timeoutMs + "ms, killed]";
                Report.log("exec timeout(" + timeoutMs + "ms): " + join(cmd));
                return r;
            }
            to.join(2000);
            te.join(2000);
            r.ran = true;
            r.exit = p.exitValue();
            r.out = so.toString();
            r.err = se.toString();
        } catch (Throwable t) {
            r.ran = false;
            r.err = t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            if (p != null) {
                try {
                    p.destroy();
                } catch (Throwable ignored) {
                }
            }
        }
        return r;
    }

    private static Thread reader(final InputStream in, final StringBuilder sink, final int cap) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                BufferedReader br = null;
                try {
                    br = new BufferedReader(new InputStreamReader(in, "UTF-8"), 8192);
                    char[] buf = new char[8192];
                    int n;
                    while ((n = br.read(buf)) > 0) {
                        if (sink.length() < cap) sink.append(buf, 0, n);
                    }
                } catch (Throwable ignored) {
                } finally {
                    try {
                        if (br != null) br.close();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }, "c1key-proc");
        t.setDaemon(true);
        t.start();
        return t;
    }

    private static String join(String[] a) {
        StringBuilder sb = new StringBuilder();
        for (String s : a) sb.append(s).append(' ');
        return sb.toString().trim();
    }

    public static Res run(String[] cmd) {
        return run(cmd, 15000);
    }

    public static Res sh(String line) {
        return run(new String[]{"/system/bin/sh", "-c", line}, 20000);
    }

    public static Res sh(String line, long timeoutMs) {
        return run(new String[]{"/system/bin/sh", "-c", line}, timeoutMs);
    }

    /**
     * 长任务（dd 备份分区等）：默认 20 秒根本不够。
     * timeoutMs 给到 30 分钟量级。
     */
    public static Res su(String line) {
        return su(line, 25000);
    }

    public static Res su(String line, long timeoutMs) {
        Res r = run(new String[]{"su", "-c", line}, timeoutMs);
        if (r.ran && r.exit == 0) return r;
        Res r2 = run(new String[]{"su", "0", "sh", "-c", line}, timeoutMs);
        if (r2.ran && r2.exit == 0) return r2;
        Res r3 = run(new String[]{"/system/xbin/su", "-c", line}, timeoutMs);
        if (r3.ran && r3.exit == 0) return r3;
        // 三种都失败：把三次的错误都带上，别让 agent 只看到第一条
        r.err = trunc(r.err, 200) + " | su0: " + trunc(r2.err + r2.out, 200)
                + " | xbin/su: " + trunc(r3.err + r3.out, 200);
        return r;
    }

    /** 交互式 su：把脚本喂给 stdin（部分 su 实现只认这种）。 */
    public static Res suStdin(String script, long timeoutMs) {
        Res r = new Res();
        Process p = null;
        try {
            p = new ProcessBuilder(new String[]{"su"}).redirectErrorStream(true).start();
            final Process fp = p;
            final StringBuilder so = new StringBuilder();
            Thread to = reader(fp.getInputStream(), so, 4 * 1024 * 1024);
            OutputStream os = p.getOutputStream();
            os.write(script.getBytes("UTF-8"));
            os.write("\nexit\n".getBytes("UTF-8"));
            os.flush();
            os.close();
            if (!p.waitFor(timeoutMs, TimeUnit.MILLISECONDS)) {
                r.timedOut = true;
                p.destroyForcibly();
                r.err = "TIMEOUT";
                r.out = so.toString();
                return r;
            }
            to.join(2000);
            r.ran = true;
            r.exit = p.exitValue();
            r.out = so.toString();
        } catch (Throwable t) {
            r.err = t.getClass().getSimpleName() + ": " + t.getMessage();
        } finally {
            if (p != null) try { p.destroy(); } catch (Throwable ignored) {}
        }
        return r;
    }

    public static Res suStdin(String script) {
        return suStdin(script, 25000);
    }

    /**
     * 读文本文件。**固定 8KB 缓冲循环读到 EOF**，完全不看 File.length()
     * （procfs/sysfs 的 st_size 是 0）。maxBytes 是上限，读到就停。
     */
    public static String readFile(String path, int maxBytes) {
        File f = new File(path);
        if (!f.exists()) return null;
        InputStream in = null;
        try {
            in = new java.io.FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream(8192);
            byte[] buf = new byte[8192];
            int n, total = 0;
            while ((n = in.read(buf)) > 0) {
                int room = maxBytes - total;
                if (room <= 0) break;
                bo.write(buf, 0, Math.min(n, room));
                total += Math.min(n, room);
                if (total >= maxBytes) break;
            }
            return new String(bo.toByteArray(), "UTF-8");
        } catch (Throwable t) {
            return "[readFile " + path + " error: " + t + "]";
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    public static boolean exists(String path) {
        try {
            return new File(path).exists();
        } catch (Throwable t) {
            return false;
        }
    }

    // ---------------- SystemProperties 反射 ----------------

    private static Method getM, setM;
    private static boolean reflTried = false;

    private static synchronized void initRefl() {
        if (reflTried) return;
        reflTried = true;
        try {
            Class<?> c = Class.forName("android.os.SystemProperties");
            getM = c.getMethod("get", String.class, String.class);
            try {
                setM = c.getMethod("set", String.class, String.class);
            } catch (Throwable t) {
                Report.log("SystemProperties.set 不可反射: " + t);
            }
        } catch (Throwable t) {
            Report.log("SystemProperties 反射失败: " + t);
        }
    }

    public static String getprop(String key) {
        initRefl();
        if (getM != null) {
            try {
                Object v = getM.invoke(null, key, "");
                if (v != null && !v.toString().isEmpty()) return v.toString();
            } catch (Throwable ignored) {
            }
        }
        Res r = run(new String[]{"/system/bin/getprop", key}, 6000);
        if (r.ran && r.ok()) return r.out.trim();
        return "";
    }

    /**
     * 设置属性。ctl.* 是只写属性，读回必然为空 —— 这类属性不做读回校验，
     * 否则日志里全是假的 FAIL，掩盖真实结果。
     */
    public static boolean setprop(String key, String val) {
        initRefl();
        boolean writeOnly = key.startsWith("ctl.");
        String how = "";
        if (setM != null) {
            try {
                setM.invoke(null, key, val);
                how = "reflection";
            } catch (Throwable t) {
                Report.log("SystemProperties.set(" + key + ") 抛异常: " + t);
            }
        }
        if (!writeOnly && !val.equals(getprop(key))) {
            Res r = run(new String[]{"/system/bin/setprop", key, val}, 6000);
            how += (how.isEmpty() ? "" : "+") + "exec(" + r.brief() + ")";
        }
        boolean ok = writeOnly || val.equals(getprop(key));
        Report.log("setprop " + key + "=" + val + " -> "
                + (ok ? "OK" : "FAIL") + (writeOnly ? "（只写属性，不校验）" : (" via " + how)));
        return ok;
    }

    /** 全量 getprop，解析成 map。 */
    public static Map<String, String> getpropAll() {
        Map<String, String> m = new LinkedHashMap<String, String>();
        Res r = run(new String[]{"/system/bin/getprop"}, 12000);
        if (r.ran && r.out.length() > 0) {
            for (String line : r.out.split("\n")) {
                // 形如: [ro.build.fingerprint]: [rk3326_32bit-user 9.0 OC 093242 test-keys]
                // "]: [" 是 4 个字符，值从 b+4 开始，到最后一个 ']' 之前结束
                int a = line.indexOf('[');
                int b = line.indexOf("]: [");
                if (a < 0 || b < 0) continue;
                String k = line.substring(a + 1, b);
                int c = line.lastIndexOf(']');
                if (c < b + 4) continue;          // 空值 [] 时 c == b+4，取到空串
                m.put(k, line.substring(b + 4, c));
            }
        }
        return m;
    }
}

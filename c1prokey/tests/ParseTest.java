import java.util.*;

/**
 * 独立验证 C1Pro Key 里两处最容易出错的字符串解析算法（与 Shell.java / Recon.java 中的实现逐字一致）：
 *   1) /proc/net/tcp 的 LISTEN 端口解析
 *   2) getprop 全量输出的 [key]: [value] 解析
 * 用 JDK 直接跑，不需要 Android。
 */
public class ParseTest {

    // ---- 与 Recon.parseProcNet 相同的算法 ----
    static TreeSet<Integer> parseProcNet(String s) {
        TreeSet<Integer> ports = new TreeSet<Integer>();
        if (s == null) return ports;
        for (String line : s.split("\n")) {
            String[] f = line.trim().split("\\s+");
            if (f.length < 4) continue;
            if (!"0A".equalsIgnoreCase(f[3])) continue;   // 0A = TCP_LISTEN
            try {
                String la = f[1];
                int c = la.lastIndexOf(':');
                if (c < 0) continue;
                ports.add(Integer.parseInt(la.substring(c + 1), 16));
            } catch (Throwable ignored) {
            }
        }
        return ports;
    }

    // ---- 与 Shell.getpropAll 相同的算法 ----
    static Map<String, String> parseGetprop(String out) {
        Map<String, String> m = new LinkedHashMap<String, String>();
        for (String line : out.split("\n")) {
            int a = line.indexOf('[');
            int b = line.indexOf("]: [");
            if (a < 0 || b < 0) continue;
            String k = line.substring(a + 1, b);
            int c = line.lastIndexOf(']');
            if (c < b + 4) continue;
            m.put(k, line.substring(b + 4, c));
        }
        return m;
    }

    static int pass = 0, fail = 0;

    static void eq(String name, Object got, Object want) {
        boolean ok = String.valueOf(got).equals(String.valueOf(want));
        System.out.println((ok ? "  PASS  " : "  FAIL  ") + name
                + "\n          got = " + got + (ok ? "" : "\n         want = " + want));
        if (ok) pass++; else fail++;
    }

    public static void main(String[] args) {
        System.out.println("== /proc/net/tcp 解析 ==");
        String tcp = String.join("\n",
                "  sl  local_address rem_address   st tx_queue rx_queue tr tm->when retrnsmt   uid  timeout inode",
                "   0: 00000000:15B3 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 12345 1 ffffffc0 100 0 0 10 0",
                "   1: 0100007F:1F90 00000000:0000 0A 00000000:00000000 00:00000000 00000000  1000        0 22222 1 ffffffc0 100 0 0 10 0",
                "   2: 0100007F:21B3 0100007F:9C40 01 00000000:00000000 00:00000000 00000000  1000        0 33333 1 ffffffc0 100 0 0 10 0",
                "   3: 00000000:0CB8 00000000:0000 0A 00000000:00000000 00:00000000 00000000     0        0 44444 1 ffffffc0 100 0 0 10 0",
                "");
        // 0x15B3=5555(adb) 0x1F90=8080 0x0CB8=3256 ; 第 3 行 st=01(ESTABLISHED) 必须被排除
        eq("LISTEN 端口集合", parseProcNet(tcp), new TreeSet<Integer>(Arrays.asList(5555, 8080, 3256)));
        eq("排除 ESTABLISHED(0x21B3=8627)", parseProcNet(tcp).contains(8627), false);
        eq("空输入", parseProcNet(""), new TreeSet<Integer>());
        eq("null 输入", parseProcNet(null), new TreeSet<Integer>());
        eq("只有表头", parseProcNet("  sl  local_address rem_address   st tx_queue"), new TreeSet<Integer>());
        eq("畸形行不崩", parseProcNet("garbage\n:::\n0: zz:zz 0A\n"), new TreeSet<Integer>());
        // 3268 = 0xCC4（HY300 系固件的非标准 ADB 端口）
        eq("识别 3268", parseProcNet("   0: 00000000:0CC4 00000000:0000 0A 0:0 0:0 0 0 0 12345 1 x 1 0 0 10 0\n")
                .contains(3268), true);

        System.out.println("\n== getprop 解析 ==");
        String props = String.join("\n",
                "[dalvik.vm.heapsize]: [512m]",
                "[ro.build.fingerprint]: [rk3326_32bit-user 9.0 OC 093242 test-keys]",
                "[ro.debuggable]: [0]",
                "[service.adb.tcp.port]: []",
                "[persist.sys.timezone]: [Asia/Shanghai]",
                "[ro.product.model]: [C1 Pro]",
                "[empty.value.with.brackets]: [a[b]c]",
                "malformed line without brackets",
                "[no.value]: ",
                "");
        Map<String, String> m = parseGetprop(props);
        eq("条目数", m.size(), 7);
        eq("fingerprint", m.get("ro.build.fingerprint"), "rk3326_32bit-user 9.0 OC 093242 test-keys");
        eq("ro.debuggable", m.get("ro.debuggable"), "0");
        eq("空值属性", m.get("service.adb.tcp.port"), "");
        eq("含空格的值", m.get("ro.product.model"), "C1 Pro");
        eq("值里带方括号", m.get("empty.value.with.brackets"), "a[b]c");
        eq("畸形行被忽略", m.containsKey("malformed line without brackets"), false);
        eq("无值行被忽略", m.containsKey("no.value"), false);
        eq("空输入", parseGetprop("").size(), 0);

        System.out.println("\n== 结果: " + pass + " PASS / " + fail + " FAIL ==");
        if (fail > 0) System.exit(1);
    }
}

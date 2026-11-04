package com.c1pro.key;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;

import org.json.JSONArray;
import org.json.JSONObject;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;

/**
 * 网络：本机地址枚举、UDP 广播信标（让 agent 不需要知道 IP 就能发现设备）、mDNS 注册。
 *
 * 极端情况考虑：
 *  - 没有 Wi-Fi / 拿不到 IP → 信标线程静默退出，屏幕与 U 盘出口不受影响；
 *  - 广播被路由器隔离 → agent 还可以用 mDNS 或直接扫段；
 *  - 端口被占 → 自动往后试 10 个端口，并把实际端口写进报告与屏幕。
 */
public final class Net {

    public static List<String> ipv4All() {
        List<String> out = new ArrayList<String>();
        try {
            Enumeration<NetworkInterface> en = NetworkInterface.getNetworkInterfaces();
            while (en.hasMoreElements()) {
                NetworkInterface ni = en.nextElement();
                if (!ni.isUp() || ni.isLoopback()) continue;
                Enumeration<InetAddress> ea = ni.getInetAddresses();
                while (ea.hasMoreElements()) {
                    InetAddress a = ea.nextElement();
                    if (a instanceof Inet4Address && !a.isLoopbackAddress()) {
                        out.add(a.getHostAddress());
                    }
                }
            }
        } catch (Throwable t) {
            Report.log("[!] ipv4All: " + t);
        }
        return out;
    }

    /** 优先返回 Wi-Fi 地址，其次任意非回环 IPv4。 */
    public static String primaryIp(Context ctx) {
        try {
            WifiManager wm = (WifiManager) ctx.getApplicationContext()
                    .getSystemService(Context.WIFI_SERVICE);
            if (wm != null) {
                WifiInfo wi = wm.getConnectionInfo();
                if (wi != null && wi.getIpAddress() != 0) {
                    int ip = wi.getIpAddress();
                    return (ip & 0xFF) + "." + ((ip >> 8) & 0xFF) + "."
                            + ((ip >> 16) & 0xFF) + "." + ((ip >> 24) & 0xFF);
                }
            }
        } catch (Throwable ignored) {
        }
        List<String> all = ipv4All();
        return all.isEmpty() ? "0.0.0.0" : all.get(0);
    }

    public static String subnetBroadcast(String ip) {
        try {
            int i = ip.lastIndexOf('.');
            if (i < 0) return "255.255.255.255";
            return ip.substring(0, i) + ".255";
        } catch (Throwable t) {
            return "255.255.255.255";
        }
    }

    /**
     * UDP 信标：每 3 秒向 255.255.255.255 与子网广播地址各发一个 JSON 包。
     * agent 侧只需在 8788 端口 listen 就能自动发现设备（无需知道 IP）。
     */
    public static Thread startBeacon(final Context ctx, final int udpPort) {
        Thread t = new Thread(new Runnable() {
            public void run() {
                DatagramSocket s = null;
                try {
                    s = new DatagramSocket();
                    s.setBroadcast(true);
                    Report.log("UDP 信标启动，端口 " + udpPort);
                    while (!Thread.currentThread().isInterrupted()) {
                        try {
                            byte[] buf = beaconPayload(ctx).toString().getBytes("UTF-8");
                            List<String> targets = new ArrayList<String>();
                            targets.add("255.255.255.255");
                            for (String ip : ipv4All()) {
                                String b = subnetBroadcast(ip);
                                if (!targets.contains(b)) targets.add(b);
                            }
                            for (String t2 : targets) {
                                try {
                                    DatagramPacket p = new DatagramPacket(buf, buf.length,
                                            new InetSocketAddress(t2, udpPort));
                                    s.send(p);
                                } catch (Throwable ignored) {
                                }
                            }
                        } catch (Throwable t3) {
                            Report.log("[!] beacon loop: " + t3);
                        }
                        try {
                            Thread.sleep(3000);
                        } catch (InterruptedException ie) {
                            return;
                        }
                    }
                } catch (Throwable t4) {
                    Report.log("[!] UDP 信标不可用（不影响屏幕/U盘出口）: " + t4);
                } finally {
                    if (s != null) try { s.close(); } catch (Throwable ignored) {}
                }
            }
        }, "c1key-beacon");
        t.setDaemon(true);
        t.start();
        return t;
    }

    public static JSONObject beaconPayload(Context ctx) {
        JSONObject o = new JSONObject();
        try {
            o.put("svc", "c1prokey");
            o.put("v", 1);
            o.put("model", android.os.Build.MODEL);
            o.put("device", android.os.Build.DEVICE);
            o.put("fingerprint", android.os.Build.FINGERPRINT);
            o.put("sdk", android.os.Build.VERSION.SDK_INT);
            o.put("ip", primaryIp(ctx));
            o.put("ips", new JSONArray(ipv4All()));
            o.put("httpPort", App.httpPort);
            o.put("adbPort", Report.section("adbResult").optInt("port", -1));
            o.put("adbOk", Report.section("adbResult").optBoolean("success", false));
            o.put("sigPerms", Report.section("perms").optInt("signatureGranted", 0));
            o.put("platformTestkey",
                    Report.section("certs").optBoolean("platformIsAospTestkey", false));
            o.put("otaTestkey", Report.section("certs").optBoolean("otaIsAospTestkey", false));
            o.put("selinuxPermissive",
                    Report.section("selinux").optBoolean("permissive", false));
            o.put("hasSu", Report.section("binaries").optBoolean("hasSu", false));
            o.put("token", RemoteService.token);
        } catch (Throwable ignored) {
        }
        return o;
    }

    /** mDNS/NSD 注册，agent 也可用 zeroconf 发现。 */
    public static void registerNsd(Context ctx, int httpPort) {
        try {
            NsdManager nm = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
            if (nm == null) return;
            NsdServiceInfo info = new NsdServiceInfo();
            info.setServiceName("c1prokey-" + android.os.Build.MODEL);
            info.setServiceType("_c1prokey._tcp.");
            info.setPort(httpPort);
            nm.registerService(info, NsdManager.PROTOCOL_DNS_SD,
                    new NsdManager.RegistrationListener() {
                        public void onServiceRegistered(NsdServiceInfo i) {
                            Report.log("NSD 已注册: " + i.getServiceName());
                        }

                        public void onRegistrationFailed(NsdServiceInfo i, int code) {
                            Report.log("[!] NSD 注册失败 code=" + code + "（不影响其它出口）");
                        }

                        public void onServiceUnregistered(NsdServiceInfo i) {
                        }

                        public void onUnregistrationFailed(NsdServiceInfo i, int code) {
                        }
                    });
        } catch (Throwable t) {
            Report.log("[!] NSD 不可用: " + t);
        }
    }
}

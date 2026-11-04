package com.c1pro.key;

import android.content.Context;
import android.os.RecoverySystem;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * 刷机 / 固件相关能力。全部围绕"不拆机"设计：
 *
 *  1) 分区枚举：/dev/block/by-name + /proc/mounts → agent 知道有哪些分区、多大、挂在哪
 *  2) OTA 包校验：RecoverySystem.verifyPackage() 用 /system/etc/security/otacerts.zip 验签
 *     → 若 OTA 证书是 AOSP testkey，我们自己签的包就能通过校验
 *  3) OTA 安装：RecoverySystem.installPackage()（需要 REBOOT 权限，平台签名可得）
 *     → 设备自动重启进 recovery 刷入，**全程不用拆机、不用 USB**
 *  4) 分区备份：有 su 时 dd 到 U 盘/内部存储（刷机的唯一安全网）
 *  5) 重启到 recovery / bootloader：PowerManager.reboot(target) 或写 misc 分区
 *
 * 红线：本类**绝不**主动写 boot/loader/uboot 分区；备份只读不写；
 *       wipe 类操作必须 agent 显式传 confirm=YES-I-UNDERSTAND。
 */
public final class Flash {

    // ------------------------------------------------------------ 分区枚举

    public static JSONObject partitions(Context ctx) {
        JSONObject o = new JSONObject();
        JSONArray byName = new JSONArray();
        List<String> dirs = new ArrayList<String>(Arrays.asList(
                "/dev/block/by-name",
                "/dev/block/platform/ff290000.dwmmc/by-name",
                "/dev/block/platform/ff300000.sdhci/by-name",
                "/dev/block/platform/ff280000.sdhci/by-name",
                "/dev/block/platform/ff270000.sdhci/by-name"));
        for (String d : dirs) {
            File f = new File(d);
            String[] l = f.list();
            if (l == null) continue;
            Arrays.sort(l);
            for (String n : l) {
                File p = new File(f, n);
                JSONObject j = new JSONObject();
                Recon.put(j, "name", n);
                Recon.put(j, "dir", d);
                try {
                    Recon.put(j, "target", p.getCanonicalPath());
                    Recon.put(j, "sizeMB", p.length() / 1048576L);
                } catch (Throwable t) {
                    Recon.put(j, "error", String.valueOf(t));
                }
                byName.put(j);
            }
        }
        Recon.put(o, "byName", byName);
        Recon.put(o, "byNameCount", byName.length());
        // 注意：这里不写 Report.log —— 本方法会被 UI 板块与 writeAll 高频调用，
        // 而写日志会触发 sink 把界面标脏，形成"每 2 秒自激重渲染"的循环。

        // /proc/mounts 里的块设备
        JSONArray mounts = new JSONArray();
        String m = Shell.readFile("/proc/mounts", 128 * 1024);
        if (m != null) {
            for (String line : m.split("\n")) {
                if (line.startsWith("/dev/")) mounts.put(line);
            }
        }
        Recon.put(o, "mounts", mounts);

        // 常见分区节点是否存在（RK3326 命名）
        JSONArray nodes = new JSONArray();
        for (String n : new String[]{"boot", "recovery", "system", "vendor", "userdata", "cache",
                "misc", "uboot", "loader", "trust", "dtb", "oem", "frp", "persist", "metadata",
                "logo", "resource", "kpanic", "env", "tee", "baseparameter"}) {
            for (String d : dirs) {
                File p = new File(d, n);
                if (p.exists()) {
                    JSONObject j = new JSONObject();
                    Recon.put(j, "name", n);
                    Recon.put(j, "path", p.getAbsolutePath());
                    try {
                        Recon.put(j, "real", p.getCanonicalPath());
                    } catch (Throwable ignored) {
                    }
                    nodes.put(j);
                    break;
                }
            }
        }
        Recon.put(o, "knownNodes", nodes);
        Recon.put(o, "hasSu", Report.section("binaries").optBoolean("hasSu", false));
        Recon.put(o, "canBackup", Report.section("binaries").optBoolean("hasSu", false));
        return o;
    }

    // ------------------------------------------------------------ OTA 校验

    /**
     * 校验一个 OTA zip 是否能被本机 recovery 接受。
     * 这一步**不重启、不改动任何东西**，是刷机前必做的判断。
     */
    public static JSONObject verifyOta(Context ctx, File zip) {
        JSONObject o = new JSONObject();
        Recon.put(o, "file", zip.getAbsolutePath());
        Recon.put(o, "size", zip.length());
        if (!zip.exists()) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "文件不存在");
            return o;
        }
        try {
            final long[] last = {0};
            RecoverySystem.verifyPackage(zip, new RecoverySystem.ProgressListener() {
                public void onProgress(int progress) {
                    if (progress - last[0] >= 25) {
                        last[0] = progress;
                        Report.log("verifyPackage " + progress + "%");
                    }
                }
            }, null);
            Recon.put(o, "ok", true);
            Recon.put(o, "note", "签名校验通过：本机 recovery 会接受这个包");
            Report.log("★★★ OTA 包签名校验通过: " + zip.getName());
        } catch (Throwable t) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", t.getClass().getName() + ": " + t.getMessage());
            Recon.put(o, "hint", "签名不匹配 → 说明 otacerts.zip 不是 AOSP testkey，"
                    + "或包没用对应私钥签；自制 OTA 这条路不通");
            Report.log("[!] OTA 校验失败: " + t);
        }
        Recon.put(o, "otaCertIsAospTestkey",
                Report.section("certs").optBoolean("otaIsAospTestkey", false));
        return o;
    }

    /**
     * 真正刷入：设备会重启进 recovery。
     * 需要 REBOOT 权限（平台签名可得）；否则退回 exec `reboot recovery` + 提示手动 sideload。
     */
    public static JSONObject installOta(Context ctx, File zip, String confirm) {
        JSONObject o = new JSONObject();
        Recon.put(o, "file", zip.getAbsolutePath());
        if (!"YES-I-UNDERSTAND".equals(confirm)) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "缺少确认参数 confirm=YES-I-UNDERSTAND（设备会立即重启进 recovery）");
            return o;
        }
        JSONObject v = verifyOta(ctx, zip);
        Recon.put(o, "verify", v);
        if (!v.optBoolean("ok", false)) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "签名校验未通过，拒绝刷入");
            return o;
        }
        try {
            RecoverySystem.installPackage(ctx, zip);
            Recon.put(o, "ok", true);
            Recon.put(o, "note", "installPackage 已调用，设备即将重启进 recovery");
            Report.log("★★★★★ RecoverySystem.installPackage 已调用: " + zip.getName());
        } catch (Throwable t) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", String.valueOf(t));
            Recon.put(o, "fallback", "可尝试：/reboot?to=recovery 后在 recovery 里 "
                    + "adb sideload '" + zip.getName() + "'（需要 OTG 口）");
            Report.log("[!] installPackage 失败: " + t);
        }
        return o;
    }

    // ------------------------------------------------------------ 分区备份

    /**
     * 有 su 时把分区 dd 出来。dest 目录建议用 U 盘上的 app 私有目录。
     *
     * 超时给到 30 分钟：dd 一个 boot(32MB) 尚可，system(1-2GB) 在 eMMC 上远超 20 秒，
     * 用短超时只会留下**残缺的 .img**（长度>0 但内容不全），比不备份更危险。
     * 完成后用分区实际大小校验，不一致就判定失败并删掉残file。
     */
    public static JSONObject backupPartition(Context ctx, String partName, File destDir) {
        JSONObject o = new JSONObject();
        Recon.put(o, "partition", partName);
        if (!Report.section("binaries").optBoolean("hasSu", false)) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "无 su，无法 dd 备份分区。备份是刷机的前提，请先取得 root");
            return o;
        }
        String dev = resolvePartition(partName);
        if (dev == null) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "找不到分区 " + partName);
            return o;
        }
        destDir.mkdirs();
        File out = new File(destDir, partName + ".img");
        if (out.exists()) out.delete();     // 别把上一次的残file当成本次结果
        Recon.put(o, "device", dev);
        Recon.put(o, "output", out.getAbsolutePath());
        // 先问分区真实大小（blockdev --getsize64），用于事后校验
        Shell.Res sz = Shell.su("blockdev --getsize64 " + dev + " 2>/dev/null || "
                + "cat /sys/block/$(basename $(readlink -f " + dev + "))/size 2>/dev/null", 20000);
        long expect = -1;
        try {
            String t = sz.out.trim();
            if (t.length() > 0) {
                // /sys/block/*/size 是 512 字节扇区数
                expect = Long.parseLong(t.split("\n")[0].trim());
                if (expect < 100000) expect *= 512;
            }
        } catch (Throwable ignored) {
        }
        Recon.put(o, "expectedBytes", expect);
        Recon.put(o, "freeBytesAtDest", destDir.getUsableSpace());
        if (expect > 0 && destDir.getUsableSpace() < expect) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "目标目录剩余空间 " + destDir.getUsableSpace()
                    + " 小于分区大小 " + expect + "，拒绝开始（否则会写满并留下残file）");
            return o;
        }
        Shell.Res r = Shell.su("dd if=" + dev + " of=" + out.getAbsolutePath()
                + " bs=1048576 && sync", 30 * 60 * 1000L);
        long got = out.length();
        Recon.put(o, "size", got);
        Recon.put(o, "exec", r.brief());
        boolean sizeOk = expect <= 0 || got == expect;
        boolean ok = r.ran && r.exit == 0 && !r.timedOut && got > 0 && sizeOk;
        Recon.put(o, "ok", ok);
        if (!ok) {
            Recon.put(o, "error", "备份失败（exit=" + r.exit + " timedOut=" + r.timedOut
                    + " got=" + got + " expect=" + expect + "）；已删除残缺文件");
            if (out.exists()) out.delete();
        }
        Report.log("备份 " + partName + " -> " + out + " : ok=" + ok + " " + r.brief());
        return o;
    }

    public static JSONObject backupAll(Context ctx, File destDir) {
        JSONObject o = new JSONObject();
        JSONArray done = new JSONArray();
        for (String n : new String[]{"uboot", "loader", "trust", "misc", "boot", "recovery",
                "dtb", "logo", "resource", "system", "vendor", "oem", "frp", "persist"}) {
            if (resolvePartition(n) == null) continue;
            done.put(backupPartition(ctx, n, destDir));
        }
        // userdata 通常很大，单独列出但不自动备份
        Recon.put(o, "backed", done);
        Recon.put(o, "userdataDevice", resolvePartition("userdata"));
        Recon.put(o, "note", "userdata 未自动备份（体积大）；需要时单独调 /backup?part=userdata");
        return o;
    }

    public static String resolvePartition(String name) {
        String[] dirs = {"/dev/block/by-name",
                "/dev/block/platform/ff290000.dwmmc/by-name",
                "/dev/block/platform/ff300000.sdhci/by-name",
                "/dev/block/platform/ff280000.sdhci/by-name",
                "/dev/block/platform/ff270000.sdhci/by-name"};
        for (String d : dirs) {
            File f = new File(d, name);
            if (f.exists()) {
                try {
                    return f.getCanonicalPath();
                } catch (Throwable t) {
                    return f.getAbsolutePath();
                }
            }
        }
        return null;
    }

    /** 读分区的一段原始字节（agent 可以只看头部，不用整块 dd）。上限 8MB，防 OOM。 */
    public static final int MAX_READ_PARTITION = 8 * 1024 * 1024;

    public static byte[] readPartition(String name, long offset, int len) {
        if (len <= 0 || len > MAX_READ_PARTITION) {
            Report.log("[!] readPartition 长度非法或超上限(" + MAX_READ_PARTITION + "): " + len);
            return null;
        }
        String dev = resolvePartition(name);
        if (dev == null) return null;
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(dev, "r");
            raf.seek(offset);
            byte[] b = new byte[len];
            int off = 0, n;
            while (off < b.length && (n = raf.read(b, off, b.length - off)) > 0) off += n;
            if (off < b.length) b = Arrays.copyOf(b, off);
            return b;
        } catch (Throwable t) {
            Report.log("[!] readPartition " + name + ": " + t + "（多半需要 root）");
            return null;
        } finally {
            if (raf != null) try { raf.close(); } catch (Throwable ignored) {}
        }
    }

    // ------------------------------------------------------------ misc 分区

    /**
     * 往 misc 分区写 bootloader 命令是不拆机进 recovery 的标准做法。
     * 需要 root。命令格式：boot-recovery\0recovery\n--update_package=...\n
     */
    public static JSONObject writeMiscRecovery(Context ctx, String updatePath, String confirm) {
        JSONObject o = new JSONObject();
        if (!"YES-I-UNDERSTAND".equals(confirm)) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "缺少 confirm=YES-I-UNDERSTAND");
            return o;
        }
        String dev = resolvePartition("misc");
        if (dev == null) {
            Recon.put(o, "ok", false);
            Recon.put(o, "error", "找不到 misc 分区");
            return o;
        }
        StringBuilder cmd = new StringBuilder("boot-recovery\nrecovery\n");
        if (updatePath != null && !updatePath.isEmpty()) {
            cmd.append("--update_package=").append(updatePath).append('\n');
        }
        Shell.Res r = Shell.su("printf '" + cmd.toString().replace("'", "")
                + "' | dd of=" + dev + " bs=1 count=256 && sync && reboot recovery");
        Recon.put(o, "ok", r.ran && r.exit == 0);
        Recon.put(o, "device", dev);
        Recon.put(o, "command", cmd.toString());
        Recon.put(o, "exec", r.brief());
        return o;
    }

    // ------------------------------------------------------------ 固件信息

    /** 收集一切与固件/升级相关的信息，供 agent 判断能不能自制 OTA。 */
    public static JSONObject firmwareInfo(Context ctx) {
        JSONObject o = new JSONObject();
        Recon.put(o, "otaCerts", Report.section("certs").optJSONArray("otaCerts"));
        Recon.put(o, "otaIsAospTestkey",
                Report.section("certs").optBoolean("otaIsAospTestkey", false));
        Recon.put(o, "platformIsAospTestkey",
                Report.section("certs").optBoolean("platformIsAospTestkey", false));
        Recon.put(o, "recoveryPartition", resolvePartition("recovery"));
        Recon.put(o, "bootPartition", resolvePartition("boot"));
        Recon.put(o, "miscPartition", resolvePartition("misc"));
        // recovery 里的属性/文件
        JSONArray rec = new JSONArray();
        for (String p : new String[]{"/cache/recovery", "/data/misc/recovery",
                "/system/bin/recovery", "/sbin/recovery"}) {
            if (Shell.exists(p)) rec.put(p);
        }
        Recon.put(o, "recoveryArtifacts", rec);
        // 厂商升级 App
        Recon.put(o, "updaterPackages",
                Report.section("components").optJSONArray("updaterPackages"));
        // /cache 与 /data 剩余空间（OTA 需要空间放包）
        try {
            android.os.StatFs sf = new android.os.StatFs("/data");
            Recon.put(o, "dataFreeMB", sf.getAvailableBytes() / 1048576L);
        } catch (Throwable ignored) {
        }
        try {
            android.os.StatFs sf = new android.os.StatFs("/cache");
            Recon.put(o, "cacheFreeMB", sf.getAvailableBytes() / 1048576L);
        } catch (Throwable ignored) {
        }
        // 是否有 A/B（决定 OTA 格式）
        Recon.put(o, "slotSuffix", Shell.getprop("ro.boot.slot_suffix"));
        Recon.put(o, "abUpdate", Shell.getprop("ro.build.ab_update"));
        Recon.put(o, "virtualAb", Shell.getprop("ro.virtual_ab.enabled"));
        Recon.put(o, "verifiedBootState", Shell.getprop("ro.boot.verifiedbootstate"));
        Recon.put(o, "flashLocked", Shell.getprop("ro.boot.flash.locked"));
        Recon.put(o, "verityMode", Shell.getprop("partition.system.verified"));
        return o;
    }
}

#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
make_ota.py —— 用 AOSP 公开测试密钥签一个 Android recovery 能接受的 OTA zip。

为什么需要它：
  康佳 C1 Pro 的版本号以 `test-keys` 结尾。如果它的 /system/etc/security/otacerts.zip
  里装的确实是 AOSP 公开的 testkey（设备上的 C1Pro Key 会直接告诉你），那么我们就能用
  **公开的私钥**签一个升级包，让厂商 recovery 自己刷进去 —— 这是唯一一条
  "不拆机、不用漏洞、拿到 /system 写入权" 的路。

两种模式：
  probe   （默认）生成一个最小包，只用来在设备上跑 POST /ota/verify 验证签名是否被接受。
                 验证通过 = 这条路走得通；不通过 = 放弃 OTA 路线，改走别的。
  payload 生成真正干活的包：把 --payload-dir 里的文件按目录结构放进 /system，
                 并执行 --script 指定的 edify 脚本（不给则用内置的安全脚本）。
                 **必须**提供 --update-binary（edify 解释器，来自目标设备 recovery 镜像
                 或同架构同版本的 AOSP recovery）；没有它 recovery 无法执行脚本。

签名实现：手写 JAR signing（MANIFEST.MF + CERT.SF + CERT.RSA），
CERT.RSA 是 detached PKCS#7 SignedData，与 AOSP signapk 的输出格式一致。

用法：
  python make_ota.py probe   -o probe.zip
  python make_ota.py probe   -o probe.zip --key platform      # 有些固件用 platform 证书验 OTA
  python make_ota.py payload -o update.zip --payload-dir payload/ --update-binary update-binary
  python make_ota.py payload -o update.zip --payload-dir payload/ --update-binary update-binary --script my.edify

依赖：pip install cryptography（本机已装 48.0.1）
"""
import argparse
import base64
import hashlib
import io
import os
import sys
import zipfile

try:
    from cryptography import x509
    from cryptography.hazmat.primitives import hashes, serialization
    from cryptography.hazmat.primitives.serialization import pkcs7
except ImportError:
    print("需要 cryptography：pip install cryptography")
    sys.exit(1)

HERE = os.path.dirname(os.path.abspath(__file__))
KEYDIR = os.path.normpath(os.path.join(HERE, "..", "keys"))

# 内置 edify 脚本：只做"新增文件 + 追加属性"，不替换任何原有文件，改前备份。
# 这是能想到的最小侵入写法；回滚 = 删掉新增目录 + 用备份还原 build.prop。
SAFE_SCRIPT = r'''
ui_print("C1Pro Key OTA: minimal-invasion payload");
run_program("/system/bin/mkdir", "-p", "/data/c1pro-backup");
run_program("/system/bin/cp", "-a", "/system/build.prop", "/data/c1pro-backup/build.prop");
ui_print("backup: /system/build.prop -> /data/c1pro-backup/build.prop");
mount("ext4", "EMMC", "/dev/block/platform/ff290000.dwmmc/by-name/system", "/system");
package_extract_dir("system", "/system");
run_program("/system/bin/sh", "-c", "grep -q persist.adb.tcp.port /system/build.prop || echo 'persist.adb.tcp.port=5555' >> /system/build.prop");
run_program("/system/bin/sh", "-c", "grep -q ro.debuggable /system/build.prop || echo 'ro.debuggable=1' >> /system/build.prop");
unmount("/system");
ui_print("done. rebooting");
'''

PROBE_SCRIPT = r'''
ui_print("C1Pro Key OTA signature probe - does nothing");
ui_print("If you can read this, the recovery accepted our testkey signature.");
'''


def b64(b):
    return base64.b64encode(b).decode("ascii")


def wrap64(s):
    """JAR 的 base64 每 72 字符换行（signapk 用 72）。"""
    return "\r\n".join(s[i:i + 72] for i in range(0, len(s), 72))


def load_key(name):
    """返回 (private_key, certificate)。name = testkey / platform / media / shared"""
    pk8 = os.path.join(KEYDIR, name + ".pk8")
    pem = os.path.join(KEYDIR, name + ".x509.pem")
    if not os.path.exists(pk8) or not os.path.exists(pem):
        raise SystemExit("找不到密钥 %s / %s（应在 %s）" % (pk8, pem, KEYDIR))
    with open(pk8, "rb") as f:
        key = serialization.load_der_private_key(f.read(), password=None)
    with open(pem, "rb") as f:
        cert = x509.load_pem_x509_certificate(f.read())
    fp = hashlib.sha256(cert.public_bytes(serialization.Encoding.DER)).hexdigest()
    print("签名密钥: %s  证书 SHA-256 = %s" % (name, fp))
    return key, cert


def jar_sign(entries, key, cert, cert_name="CERT"):
    """
    entries: [(zipname, bytes)]，按写入顺序。
    返回完整的 zip 字节（含 META-INF/MANIFEST.MF、CERT.SF、CERT.RSA）。
    """
    # ---- MANIFEST.MF ----
    mf = io.StringIO()
    mf.write("Manifest-Version: 1.0\r\n")
    mf.write("Built-By: Generated-by-C1ProKey\r\n")
    mf.write("Created-By: 1.0 (Android SignApk)\r\n")
    mf.write("\r\n")
    for name, data in entries:
        d = hashlib.sha256(data).digest()
        mf.write("Name: %s\r\n" % name)
        mf.write("SHA-256-Digest: %s\r\n" % b64(d))
        mf.write("\r\n")
    mf_bytes = mf.getvalue().encode("utf-8")

    # ---- CERT.SF ----
    sf = io.StringIO()
    sf.write("Signature-Version: 1.0\r\n")
    sf.write("Created-By: 1.0 (Android SignApk)\r\n")
    sf.write("SHA-256-Digest-Manifest: %s\r\n" % b64(hashlib.sha256(mf_bytes).digest()))
    sf.write("\r\n")
    for name, _ in entries:
        # SF 里每条的摘要 = 该条在 MANIFEST.MF 中那一节（含结尾空行）的 SHA-256
        section = ("Name: %s\r\nSHA-256-Digest: %s\r\n\r\n" % (
            name, b64(hashlib.sha256(dict(entries)[name]).digest()))).encode("utf-8")
        sf.write("Name: %s\r\n" % name)
        sf.write("SHA-256-Digest: %s\r\n" % b64(hashlib.sha256(section).digest()))
        sf.write("\r\n")
    sf_bytes = sf.getvalue().encode("utf-8")

    # ---- CERT.RSA (detached PKCS#7 over CERT.SF) ----
    rsa = (pkcs7.PKCS7SignatureBuilder()
           .set_data(sf_bytes)
           .add_signer(cert, key, hashes.SHA256())
           .sign(serialization.Encoding.DER, [pkcs7.PKCS7Options.Binary]))

    out = io.BytesIO()
    with zipfile.ZipFile(out, "w", zipfile.ZIP_DEFLATED) as z:
        # META-INF 三个文件放最前（与 signapk 一致，recovery 按名字找，顺序其实无所谓）
        for n, d in (("META-INF/MANIFEST.MF", mf_bytes),
                     ("META-INF/%s.SF" % cert_name, sf_bytes),
                     ("META-INF/%s.RSA" % cert_name, rsa)):
            zi = zipfile.ZipInfo(n, date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, d)
        for name, data in entries:
            zi = zipfile.ZipInfo(name, date_time=(2026, 1, 1, 0, 0, 0))
            zi.compress_type = zipfile.ZIP_DEFLATED
            zi.external_attr = 0o644 << 16
            z.writestr(zi, data)
    return out.getvalue()


def collect_payload(payload_dir):
    """把目录内容映射成 zip 条目：payload/system/x/y -> system/x/y"""
    entries = []
    for root, _dirs, files in os.walk(payload_dir):
        for fn in sorted(files):
            full = os.path.join(root, fn)
            rel = os.path.relpath(full, payload_dir).replace(os.sep, "/")
            with open(full, "rb") as f:
                entries.append((rel, f.read()))
            print("  + %s (%d B)" % (rel, os.path.getsize(full)))
    return entries


def main():
    ap = argparse.ArgumentParser(description=__doc__,
                                 formatter_class=argparse.RawDescriptionHelpFormatter)
    ap.add_argument("mode", choices=["probe", "payload"])
    ap.add_argument("-o", "--output", required=True, help="输出的 zip 路径")
    ap.add_argument("--key", default="testkey",
                    help="AOSP 密钥名：testkey(默认，OTA 通常用它) / platform / media / shared")
    ap.add_argument("--cert-name", default="CERT", help="META-INF 里的签名文件名前缀")
    ap.add_argument("--payload-dir", help="payload 模式：要放进包里的目录（内含 system/... 结构）")
    ap.add_argument("--update-binary", help="payload 模式：edify 解释器二进制（必需）")
    ap.add_argument("--script", help="payload 模式：自定义 edify 脚本文件（默认用内置安全脚本）")
    a = ap.parse_args()

    key, cert = load_key(a.key)
    entries = []

    if a.mode == "probe":
        entries.append(("META-INF/com/google/android/update-script", PROBE_SCRIPT.encode("utf-8")))
        entries.append(("META-INF/com/google/android/updater-script", PROBE_SCRIPT.encode("utf-8")))
        entries.append(("README-C1PROKEY.txt",
                        ("这是一个签名探针包，不含 update-binary，recovery 不会执行任何东西。\n"
                         "它唯一的用途是让设备上的 C1Pro Key 调 RecoverySystem.verifyPackage()\n"
                         "验证「厂商 recovery 是否接受 AOSP %s 证书签名的包」。\n" % a.key).encode("utf-8")))
        print("模式: probe（只验签名，不含 update-binary，不会改动设备）")
    else:
        if not a.payload_dir or not os.path.isdir(a.payload_dir):
            raise SystemExit("payload 模式需要 --payload-dir 指向一个存在的目录")
        if not a.update_binary or not os.path.isfile(a.update_binary):
            raise SystemExit(
                "payload 模式需要 --update-binary（edify 解释器）。\n"
                "它来自目标设备 recovery 镜像里的 META-INF/com/google/android/update-binary，\n"
                "或同架构(armeabi-v7a)同 Android 版本的 AOSP recovery。\n"
                "没有它 recovery 无法执行 updater-script —— 请先用 C1Pro Key 的 /backup 或\n"
                "拆机读出 recovery 分区，再从中提取。")
        script = SAFE_SCRIPT
        if a.script:
            with open(a.script, "rb") as f:
                script = f.read().decode("utf-8")
        with open(a.update_binary, "rb") as f:
            ub = f.read()
        entries.append(("META-INF/com/google/android/update-binary", ub))
        entries.append(("META-INF/com/google/android/update-script", script.encode("utf-8")))
        entries.append(("META-INF/com/google/android/updater-script", script.encode("utf-8")))
        entries.extend(collect_payload(a.payload_dir))
        print("模式: payload（%d 个条目，update-binary %d B）" % (len(entries), len(ub)))

    data = jar_sign(entries, key, cert, a.cert_name)
    with open(a.output, "wb") as f:
        f.write(data)
    print("\n已生成 %s (%d B)" % (a.output, len(data)))
    print("下一步：")
    print("  python agent.py --host <ip> ota_verify %s     # 先验签，不重启" % os.path.basename(a.output))
    if a.mode == "payload":
        print("  python agent.py --host <ip> ota_install %s --yes   # 验签通过后才刷（会重启）"
              % os.path.basename(a.output))
    else:
        print("  验签通过 → 说明 OTA 路线可行，再用 payload 模式做真正的包")
        print("  验签失败 → 放弃 OTA 路线，改走工程 Activity 自动点击 / 遥控器工厂菜单 / 拆机")


if __name__ == "__main__":
    main()

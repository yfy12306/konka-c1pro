#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""验证 spider jar 与 FongMi APK 的实际可下载路径（本机 GitHub Release 资产历史上被墙）。"""
import json
import os
import ssl
import sys
import time
import urllib.parse
import urllib.request

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
HERE = os.path.dirname(os.path.abspath(__file__))
ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE


def fix(u):
    p = urllib.parse.urlsplit(u)
    h = p.hostname or ""
    try:
        h = h.encode("idna").decode("ascii")
    except Exception:
        h = urllib.parse.quote(h, safe="")
    nl = h + ((":%d" % p.port) if p.port else "")
    return urllib.parse.urlunsplit((p.scheme, nl, urllib.parse.quote(p.path, safe="/%"),
                                    urllib.parse.quote(p.query, safe="=&%"), ""))


def head_size(url, ua="okhttp/4.9.1", timeout=18, download=0):
    """download=0 只取头；>0 则真下这么多字节验证内容。"""
    t0 = time.time()
    try:
        req = urllib.request.Request(fix(url), headers={"User-Agent": ua})
        if download:
            req.add_header("Range", "bytes=0-%d" % (download - 1))
        with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
            code = r.getcode()
            cl = r.headers.get("Content-Length")
            ct = r.headers.get("Content-Type")
            body = r.read(download) if download else b""
            return {"ok": True, "http": code, "len": cl, "ct": ct,
                    "ms": int((time.time() - t0) * 1000), "got": len(body),
                    "magic": body[:4].hex() if body else ""}
    except Exception as e:
        return {"ok": False, "err": "%s: %s" % (type(e).__name__, str(e)[:70]),
                "ms": int((time.time() - t0) * 1000)}


JARS = [
    ("俊佬 top98_1.jar", "http://home.jundie.top:81/jar/top98_1.jar"),
    ("香雅情 spider.jar", "https://play.iptv365.org/香雅情/spider.jar"),
    ("挺好分享 ztha.jar", "https://ztha.top/TVBox/ztha.jar"),
    ("动漫城 fan.jar(jihulab)", "https://jihulab.com/clear1/yingmi/-/raw/main/jar/fan.jar"),
    ("qist fan.txt(gh-proxy)", "https://gh-proxy.com/https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/jar/fan.txt"),
    ("qist fan.txt(raw)", "https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/jar/fan.txt"),
    ("qist custom_spider.jar(raw)", "https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/jar/custom_spider.jar"),
]

APKS = [
    ("FongMi 官方 Release(直连)", "https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk"),
    ("FongMi via gh-proxy.com", "https://gh-proxy.com/https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk"),
    ("FongMi via gh-proxy.net", "https://gh-proxy.net/https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk"),
    ("FongMi via github.moeyy.xyz", "https://github.moeyy.xyz/https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk"),
    ("FongMi via ghfast.top", "https://ghfast.top/https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk"),
    ("Effangyi/tvapp 仓库内 APK(raw)", "https://raw.githubusercontent.com/Effangyi/tvapp/main/影视/FongMi影视/README.md"),
]

if __name__ == "__main__":
    print("=" * 100)
    print("A. spider jar 可达性（jar 死了 type=3 站点全废；type=1 采集站不受影响）")
    print("=" * 100)
    for nm, u in JARS:
        r = head_size(u, download=16)
        if r["ok"]:
            print("  ✔ %-26s HTTP %s  Content-Length=%-10s %s  %dms  magic=%s" % (
                nm, r["http"], r["len"], (r["ct"] or "")[:18], r["ms"], r["magic"]))
        else:
            print("  ✘ %-26s %s" % (nm, r["err"]))

    print("\n" + "=" * 100)
    print("B. FongMi APK 下载路径（leanback-armeabi_v7a = TV界面 + 32位，正好对这台机器）")
    print("=" * 100)
    for nm, u in APKS:
        r = head_size(u, download=4)
        if r["ok"]:
            note = ""
            if r["magic"] == "504b0304":
                note = " ← 是 ZIP/APK ✔"
            print("  ✔ %-30s HTTP %s len=%-10s %dms%s" % (nm, r["http"], r["len"], r["ms"], note))
        else:
            print("  ✘ %-30s %s" % (nm, r["err"]))

    print("\n提示：APK 也可用 api.github.com 拿 browser_download_url 再配镜像；")
    print("      或直接用本机已验证可达的 codeload.github.com 拉仓库源码自行编译。")

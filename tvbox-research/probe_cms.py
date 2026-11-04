#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
抓采集站的真实分类表 + 验证搜索，然后生成一份为 RK3326/1GB/Android 9 定制的
TVBox/FongMi 配置（只用 type=1 的 CMS JSON 接口，不依赖 spider jar）。
"""
import json
import os
import ssl
import sys
import time
import urllib.parse
import urllib.request

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
HERE = os.path.dirname(os.path.abspath(__file__))
UA = "okhttp/4.9.1"
ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE

CMS = [
    ("暴風", "https://bfzyapi.com/api.php/provide/vod"),
    ("非凡", "http://cj.ffzyapi.com/api.php/provide/vod"),
    ("量子", "https://cj.lziapi.com/api.php/provide/vod"),
    ("海外看", "https://haiwaikan.com/api.php/provide/vod"),
    ("索尼", "https://suoniapi.com/api.php/provide/vod"),
    ("快帆", "https://api.kuaifan.tv/api.php/provide/vod"),
    ("光速", "https://api.guangsuapi.com/api.php/provide/vod"),
    ("紅牛", "https://www.hongniuzy2.com/api.php/provide/vod"),
    ("閃電", "https://sdzyapi.com/api.php/provide/vod"),
    ("臥龍", "https://collect.wolongzyw.com/api.php/provide/vod"),
    ("快车", "https://caiji.kuaichezy.org/api.php/provide/vod"),
    ("旺旺", "https://wwzy.tv/api.php/provide/vod"),
    ("天空", "https://api.tiankongapi.com/api.php/provide/vod"),
    ("八戒", "http://cj.bajiecaiji.com/inc/apijson_vod.php"),
    ("樱花", "https://m3u8.apiyhzy.com/api.php/provide/vod"),
    ("华为", "https://cj.hwzy.me/api.php/provide/vod"),
]


def get(url, timeout=14, maxbytes=1_500_000):
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
        return r.read(maxbytes)


def probe(name, api):
    out = {"name": name, "api": api}
    t0 = time.time()
    try:
        data = get(api + "?ac=videolist&pg=1")
        out["ms"] = int((time.time() - t0) * 1000)
        j = json.loads(data.decode("utf-8", "replace"))
    except Exception as e:
        out["err"] = "%s: %s" % (type(e).__name__, str(e)[:60])
        return out
    out["total"] = j.get("total")
    out["pagecount"] = j.get("pagecount")
    cls = j.get("class") or []
    out["classes"] = [{"type_id": c.get("type_id"), "type_name": c.get("type_name")} for c in cls]
    lst = j.get("list") or []
    out["sample"] = [str(x.get("vod_name")) for x in lst[:5]]
    # 搜索验证
    try:
        q = urllib.parse.quote("复仇")
        d2 = get(api + "?ac=videolist&wd=" + q, timeout=16)
        j2 = json.loads(d2.decode("utf-8", "replace"))
        l2 = j2.get("list") or []
        out["search_ok"] = len(l2) > 0
        out["search_hits"] = len(l2)
        out["search_sample"] = [str(x.get("vod_name")) for x in l2[:4]]
    except Exception as e:
        out["search_ok"] = False
        out["search_err"] = str(e)[:60]
    # 播放地址是否直接可用（vod_play_url）
    if lst:
        pu = str(lst[0].get("vod_play_url", ""))
        out["play_from"] = lst[0].get("vod_play_from")
        out["play_url_head"] = pu[:90]
        out["has_m3u8"] = ".m3u8" in pu
    out["ok"] = True
    return out


def main():
    results = []
    for nm, api in CMS:
        r = probe(nm, api)
        if r.get("ok"):
            print("✔ %-6s %5dms  片库=%-8s 分类=%-3d 搜索=%s(%s) m3u8=%s" % (
                nm, r.get("ms", 0), r.get("total"), len(r.get("classes", [])),
                r.get("search_ok"), r.get("search_hits"), r.get("has_m3u8")))
            names = [c["type_name"] for c in r.get("classes", [])]
            print("        分类: %s" % " / ".join(names[:26]))
            print("        搜索样例: %s" % " / ".join(r.get("search_sample", [])))
        else:
            print("✘ %-6s %s" % (nm, r.get("err")))
        results.append(r)
    with open(os.path.join(HERE, "cms-probe.json"), "w", encoding="utf-8") as f:
        json.dump(results, f, ensure_ascii=False, indent=1)
    ok = [r for r in results if r.get("ok") and r.get("search_ok")]
    print("\n可用且搜索正常的采集站: %d 个 -> %s" % (len(ok), ", ".join(r["name"] for r in ok)))


if __name__ == "__main__":
    main()

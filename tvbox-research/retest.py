#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""修正 IDN/中文域名编码后重测；并深挖指定配置的站点构成。"""
import json
import os
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
HERE = os.path.dirname(os.path.abspath(__file__))
UA = "okhttp/4.9.1"
ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE

KW = {
    "欧美": ["欧美", "美剧", "英语", "海外", "Netflix", "HBO", "IMDb"],
    "日韩": ["日韩", "韩剧", "日剧", "韩国", "日本", "韓"],
    "动漫": ["动漫", "動畫", "动画", "番剧", "anime"],
    "国产": ["国产", "内地", "大陆", "华语", "央视", "奇艺", "腾讯", "优酷", "芒果", "哔哩"],
    "港台": ["港剧", "台剧", "TVB", "港台"],
    "网盘": ["阿里", "夸克", "百度", "迅雷", "天翼", "115", "UC", "网盘", "云盘", "盤"],
}


def fix_url(u):
    """把含中文/IDN 的 URL 转成 urllib 能发的 ASCII 形式。"""
    p = urllib.parse.urlsplit(u)
    host = p.hostname or ""
    try:
        host = host.encode("idna").decode("ascii")
    except Exception:
        host = urllib.parse.quote(host, safe="")
    netloc = host + ((":%d" % p.port) if p.port else "")
    path = urllib.parse.quote(p.path, safe="/%")
    query = urllib.parse.quote(p.query, safe="=&%")
    return urllib.parse.urlunsplit((p.scheme, netloc, path, query, ""))


def get(url, timeout=14, maxbytes=2_000_000):
    req = urllib.request.Request(fix_url(url), headers={"User-Agent": UA})
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
        return r.getcode(), r.read(maxbytes)


def cov(blob):
    return [k for k, v in KW.items() if any(x in blob for x in v)]


def test(name, url):
    t0 = time.time()
    try:
        code, data = get(url)
        ms = int((time.time() - t0) * 1000)
    except Exception as e:
        return {"name": name, "url": url, "err": "%s: %s" % (type(e).__name__, str(e)[:60])}
    s = data.decode("utf-8", "replace").lstrip("\ufeff").strip()
    try:
        j = json.loads(s)
    except Exception:
        return {"name": name, "url": url, "http": code, "ms": ms,
                "err": "非JSON: %s" % s[:60].replace("\n", " ")}
    r = {"name": name, "url": url, "http": code, "ms": ms, "bytes": len(data)}
    if isinstance(j, dict) and "urls" in j:
        r["kind"] = "多仓"; r["lines"] = len(j["urls"]); return r
    sites = (j.get("sites") or []) if isinstance(j, dict) else []
    r["kind"] = "单仓"; r["sites"] = len(sites)
    r["spider"] = (j.get("spider") or "")[:80]
    r["regions"] = cov(json.dumps(sites, ensure_ascii=False))
    types = {}
    for x in sites:
        types[str(x.get("type"))] = types.get(str(x.get("type")), 0) + 1
    r["types"] = types
    r["names"] = [str(x.get("name", "")) for x in sites]
    return r


RETRY = [
    ("蜗牛科技", "https://tv.蜗牛.top/svip"),
    ("天微", "https://play.iptv365.org/天微/api.json"),
    ("开心软件", "https://play.iptv365.org/天天开心/api.json"),
    ("香雅情", "https://play.iptv365.org/香雅情/api.json"),
    ("南风", "https://play.iptv365.org/南风/api.json"),
    ("白嫖", "https://play.iptv365.org/白嫖/api.json"),
    ("戏曲音乐", "https://play.iptv365.org/戏曲音乐/api.json"),
    ("短剧频道", "https://play.iptv365.org/短剧频道/api.json"),
    ("摸鱼儿", "http://我不是.摸鱼儿.com"),
    ("饭太硬", "http://www.饭太硬.net/tv"),
    ("王二小", "http://new.王二小放牛娃.top/"),
    ("嗷呜", "http://itv666.cc/aowu/config.webp"),
    ("小米", "http://www.mpanso.com/小米/DEMO.json"),
    ("菜妮丝", "https://tv.xn--yhqu5zs87a.top"),
    ("俊佬", "http://home.jundie.top:81/top98.json"),
    ("老刘备", "https://raw.liucn.cc/box/m.json"),
    ("蜂蜜官方demo", "https://cdn.jsdelivr.net/gh/FongMi/CatVodSpider@main/json/demo.json"),
    ("挺好分享", "https://ztha.top/TVBox/thdjk.json"),
    ("科技长青", "https://13413.kstore.space/tv/changqing.json"),
    ("动漫城", "https://www.yingm.cc/dm/dm.json"),
    ("天天", "http://cdn.qiaoji8.com/tvbox.json"),
    ("TV", "http://tv.nxog.top/m"),
    ("驸马", "http://fmys.top/fmys.json"),
    ("巧技", "http://pandown.pro/tvbox/tvbox.json"),
    ("聚玩盒子", "http://xhztv.top/4k.json"),
    ("小盒子", "http://xhztv.top/xhz"),
    ("东曦视界", "https://box.iqinu.com/"),
    ("真心", "https://www.252035.xyz/z/FongMi.json"),
]

if __name__ == "__main__":
    print("=" * 104)
    print("重测（已修正 IDN/中文域名编码）")
    print("=" * 104)
    good = []
    for nm, u in RETRY:
        r = test(nm, u)
        if r.get("err"):
            print("  ✘ %-12s %s" % (nm, r["err"]))
        elif r.get("kind") == "多仓":
            print("  ✔ %-12s 多仓 %d 条线路  %dms" % (nm, r["lines"], r["ms"]))
            good.append(r)
        else:
            print("  ✔ %-12s sites=%-4d types=%-22s regions=%-26s %dms" % (
                nm, r["sites"], str(r["types"]), ",".join(r.get("regions", [])), r["ms"]))
            print("        spider: %s" % (r.get("spider") or "(无 jar)"))
            good.append(r)
    singles = [r for r in good if r.get("kind") == "单仓"]
    singles.sort(key=lambda r: (-len(r.get("regions", [])), -(r.get("sites") or 0)))
    print("\n--- 可用单仓排名（地区覆盖优先，其次站点数）---")
    for r in singles:
        nojar = "无jar✔" if not r.get("spider") else "需jar"
        print("  %-12s sites=%-4d %-8s regions=%-28s %s" % (
            r["name"], r["sites"], nojar, ",".join(r.get("regions", [])), r["url"]))
    with open(os.path.join(HERE, "retest.json"), "w", encoding="utf-8") as f:
        json.dump(good, f, ensure_ascii=False, indent=1)

    print("\n" + "=" * 104)
    print("深挖：俊佬 top98.json（覆盖最全的那个）")
    print("=" * 104)
    for r in good:
        if r["name"] == "俊佬" and r.get("names"):
            for i, n in enumerate(r["names"]):
                print("   [%2d] %s" % (i, n))

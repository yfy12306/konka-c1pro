#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
实测 TVBox/FongMi 接口可用性：
  1) 多仓列表里每条线路：能否访问、是否合法配置、站点数、地区覆盖
  2) 配置里的 spider jar：能否下载（jar 死了整个配置就废了）
  3) 采集站 CMS API（type=0/1，api.php/provide/vod）：能否返回真实影片数据
输出按"可用性 + 覆盖度"排序的表，直接照着选。
"""
import json
import os
import re
import socket
import ssl
import sys
import time
import urllib.error
import urllib.parse
import urllib.request

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
socket.setdefaulttimeout(14)
UA = "okhttp/4.9.1"          # TVBox/FongMi 的默认 UA，部分站点会校验
HERE = os.path.dirname(os.path.abspath(__file__))

KW = {
    "欧美": ["欧美", "美剧", "英语", "海外", "Netflix", "HBO", "IMDb", "imdb", "西方"],
    "日韩": ["日韩", "韩剧", "日剧", "韩国", "日本", "韓", "日"],
    "动漫": ["动漫", "動畫", "动画", "番剧", "anime", "Anime"],
    "国产": ["国产", "内地", "大陆", "华语", "央视", "卫视", "奇艺", "腾讯", "优酷", "芒果", "哔哩"],
    "港台": ["港剧", "台剧", "TVB", "港台"],
    "网盘": ["阿里", "夸克", "百度", "迅雷", "天翼", "115", "UC", "网盘", "云盘", "盤"],
}

ctx = ssl.create_default_context()
ctx.check_hostname = False
ctx.verify_mode = ssl.CERT_NONE


def get(url, timeout=14, maxbytes=3_000_000):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Accept": "*/*"})
    with urllib.request.urlopen(req, timeout=timeout, context=ctx) as r:
        code = r.getcode()
        data = r.read(maxbytes)
        return code, data


def try_json(raw):
    s = raw.decode("utf-8", "replace").lstrip("\ufeff").strip()
    # 有些接口返回 JSONP 或前面带 BOM/空白
    try:
        return json.loads(s), s
    except Exception:
        m = re.search(r"[\{\[].*[\}\]]", s, re.S)
        if m:
            try:
                return json.loads(m.group(0)), s
            except Exception:
                pass
    return None, s


def coverage(blob):
    out = []
    for region, kws in KW.items():
        if any(k in blob for k in kws):
            out.append(region)
    return out


def test_config(name, url):
    r = {"name": name, "url": url}
    t0 = time.time()
    try:
        code, data = get(url)
        r["ms"] = int((time.time() - t0) * 1000)
        r["http"] = code
        r["bytes"] = len(data)
    except urllib.error.HTTPError as e:
        r["err"] = "HTTP %s" % e.code
        return r
    except Exception as e:
        r["err"] = "%s: %s" % (type(e).__name__, str(e)[:70])
        return r
    j, s = try_json(data)
    if j is None:
        r["err"] = "非 JSON（前 80 字符: %s）" % s[:80].replace("\n", " ")
        return r
    if isinstance(j, dict) and "urls" in j:
        r["kind"] = "多仓"
        r["lines"] = len(j["urls"])
        r["regions"] = coverage(s)
        return r
    if not isinstance(j, dict):
        r["err"] = "JSON 结构不是对象"
        return r
    sites = j.get("sites", []) or []
    r["kind"] = "单仓"
    r["sites"] = len(sites)
    r["lives"] = len(j.get("lives", []) or [])
    r["parses"] = len(j.get("parses", []) or [])
    r["spider"] = (j.get("spider") or "")[:90]
    types = {}
    for x in sites:
        types[str(x.get("type"))] = types.get(str(x.get("type")), 0) + 1
    r["types"] = types
    r["regions"] = coverage(json.dumps(sites, ensure_ascii=False))
    names = " ".join(str(x.get("name", "")) for x in sites)
    r["sample"] = names[:180]
    return r


def test_cms(name, api):
    """采集站 CMS：拉第一页看是否返回真实影片列表。"""
    r = {"name": name, "api": api}
    url = api + ("&" if "?" in api else "?") + "ac=videolist&pg=1"
    t0 = time.time()
    try:
        code, data = get(url, timeout=16, maxbytes=400_000)
        r["ms"] = int((time.time() - t0) * 1000)
        r["http"] = code
    except Exception as e:
        r["err"] = "%s: %s" % (type(e).__name__, str(e)[:60])
        return r
    try:
        j = json.loads(data.decode("utf-8", "replace"))
    except Exception as e:
        r["err"] = "非 JSON: %s" % str(e)[:40]
        return r
    lst = j.get("list") or []
    r["total"] = j.get("total")
    r["pagecount"] = j.get("pagecount")
    r["got"] = len(lst)
    if lst:
        r["titles"] = " / ".join(str(x.get("vod_name", "")) for x in lst[:6])
        # 分类里有没有欧美/日韩
        cls = json.dumps(j.get("class") or [], ensure_ascii=False)
        r["regions"] = coverage(cls + json.dumps(lst[:20], ensure_ascii=False))
    r["ok"] = len(lst) > 0
    return r


def main():
    which = sys.argv[1] if len(sys.argv) > 1 else "all"

    if which in ("all", "repo"):
        print("=" * 100)
        print("A. 多仓线路实测（来自 yangxiaoge/tvbox_cust 的 多仓.json）")
        print("=" * 100)
        p = os.path.join(HERE, "yangxiaoge_tvbox_cust_tvbox_多仓.json")
        with open(p, "rb") as f:
            multi = json.loads(f.read().decode("utf-8", "replace"))
        urls = multi.get("urls", [])
        results = []
        for i, it in enumerate(urls):
            nm, u = it.get("name", "?"), it.get("url", "")
            if not u:
                continue
            res = test_config(nm, u)
            results.append(res)
            tag = "✔" if not res.get("err") else "✘"
            extra = ""
            if res.get("kind") == "单仓":
                extra = "sites=%-4d %s" % (res.get("sites", 0), ",".join(res.get("regions", [])))
            elif res.get("kind") == "多仓":
                extra = "多仓 lines=%d" % res.get("lines", 0)
            print("  %s [%2d] %-16s %-9s %s%s" % (
                tag, i, nm[:16], (str(res.get("http", "")) + " " + str(res.get("ms", "")) + "ms")[:9],
                extra, ("  ERR: " + res["err"]) if res.get("err") else ""))
        good = [r for r in results if not r.get("err") and r.get("kind") == "单仓"]
        good.sort(key=lambda r: (-len(r.get("regions", [])), -(r.get("sites") or 0)))
        print("\n  --- 可用单仓按「地区覆盖 + 站点数」排序 ---")
        for r in good[:20]:
            print("   %-16s sites=%-4d regions=%-28s %s" % (
                r["name"][:16], r.get("sites", 0), ",".join(r.get("regions", [])), r["url"][:88]))
        with open(os.path.join(HERE, "repo-test.json"), "w", encoding="utf-8") as f:
            json.dump(results, f, ensure_ascii=False, indent=1)

    if which in ("all", "qist"):
        print("\n" + "=" * 100)
        print("B. qist/tvbox 各配置的 spider jar 可达性（jar 死了配置就废了）")
        print("=" * 100)
        base = "https://gh-proxy.com/https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/"
        for fn in ["0821.json", "0825.json", "0826.json", "0827.json", "367.json"]:
            p = os.path.join(HERE, "qist_tvbox_" + fn)
            if not os.path.exists(p):
                continue
            with open(p, "rb") as f:
                j = json.loads(f.read().decode("utf-8", "replace"))
            sp = j.get("spider", "")
            print("  %s  sites=%d" % (fn, len(j.get("sites", []))))
            print("     spider 原始值: %s" % sp[:110])
            if sp.startswith("./") or sp.startswith("jar/"):
                cand = [base + sp.split(";")[0].lstrip("./"),
                        "https://raw.githubusercontent.com/qist/tvbox/refs/heads/master/" + sp.split(";")[0].lstrip("./")]
            elif sp.startswith("http"):
                cand = [sp.split(";")[0]]
            else:
                cand = []
            for c in cand:
                try:
                    code, data = get(c, timeout=16, maxbytes=200_000)
                    print("     ✔ %s  HTTP %s  %d B(前200KB)" % (c[:96], code, len(data)))
                    break
                except Exception as e:
                    print("     ✘ %s  %s" % (c[:96], str(e)[:60]))

    if which in ("all", "cms"):
        print("\n" + "=" * 100)
        print("C. 采集站 CMS API 实测（type=1，最轻量最稳，直接返回影片 JSON）")
        print("=" * 100)
        cms = [
            ("海外看", "https://haiwaikan.com/api.php/provide/vod"),
            ("暴風", "https://bfzyapi.com/api.php/provide/vod"),
            ("索尼", "https://suoniapi.com/api.php/provide/vod"),
            ("快帆", "https://api.kuaifan.tv/api.php/provide/vod"),
            ("量子", "https://cj.lziapi.com/api.php/provide/vod"),
            ("非凡", "http://cj.ffzyapi.com/api.php/provide/vod"),
        ]
        ok = []
        for nm, api in cms:
            r = test_cms(nm, api)
            if r.get("ok"):
                print("  ✔ %-6s %5dms total=%-8s 拿到 %d 条  地区=%s" % (
                    nm, r.get("ms", 0), r.get("total"), r.get("got", 0), ",".join(r.get("regions", []))))
                print("        样例: %s" % r.get("titles", "")[:110])
                ok.append(r)
            else:
                print("  ✘ %-6s %s" % (nm, r.get("err", "无数据")))
        with open(os.path.join(HERE, "cms-test.json"), "w", encoding="utf-8") as f:
            json.dump(ok, f, ensure_ascii=False, indent=1)


if __name__ == "__main__":
    main()

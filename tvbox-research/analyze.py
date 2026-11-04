#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""分析 TVBox/FongMi 配置：站点数、地区覆盖、spider jar、多仓结构。"""
import json
import os
import re
import sys
import urllib.request

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
D = os.path.join(os.path.dirname(os.path.abspath(__file__)))

# 地区/内容覆盖关键词
KW = {
    "欧美": ["欧美", "美剧", "英语", "西方", "海外", "Netflix", "HBO", "Disney", "IMDb", "imdb"],
    "日韩": ["日韩", "韩剧", "日剧", "韩国", "日本", "动漫", "番剧", "动画"],
    "国产": ["国产", "内地", "大陆", "华语", "央视", "卫视", "爱优腾", "奇艺", "腾讯", "优酷", "芒果", "哔哩"],
    "港台": ["港剧", "台剧", "TVB", "港台"],
    "网盘": ["阿里", "夸克", "百度", "迅雷", "天翼", "115", "UC", "网盘", "云盘"],
    "采集站": ["采集", "资源站", "zy", "cms", "苹果", "非凡", "量子", "光速", "红牛", "闪电", "快车", "卧龙"],
}


def load(p):
    with open(p, "rb") as f:
        raw = f.read().decode("utf-8", "replace")
    # 有些配置带注释或 BOM
    raw = raw.lstrip("\ufeff")
    try:
        return json.loads(raw), raw
    except Exception as e:
        return None, raw


def analyze(path):
    name = os.path.basename(path)
    data, raw = load(path)
    print("=" * 78)
    print("文件: %s  (%d B)" % (name, len(raw)))
    if data is None:
        print("  ✘ 不是合法 JSON（可能是多仓入口或纯文本）")
        print("  前 300 字符: %s" % raw[:300].replace("\n", " "))
        return
    if isinstance(data, list):
        print("  类型: 数组（多仓列表），共 %d 条" % len(data))
        for i, it in enumerate(data[:20]):
            if isinstance(it, dict):
                print("   [%d] %s | %s" % (i, it.get("name", "?"), it.get("url", "?")))
        return

    # 多仓格式：{"urls":[...]}
    if "urls" in data:
        urls = data["urls"]
        print("  类型: 多仓（urls），共 %d 条线路" % len(urls))
        for i, it in enumerate(urls):
            print("   [%2d] %-22s %s" % (i, it.get("name", "?"), it.get("url", "?")))
        return

    sites = data.get("sites", [])
    lives = data.get("lives", [])
    parses = data.get("parses", [])
    flags = data.get("flags", [])
    spider = data.get("spider", "")
    print("  类型: 单仓完整配置")
    print("  点播站点 sites = %d   直播 lives = %d   解析 parses = %d   flags = %d"
          % (len(sites), len(lives), len(parses), len(flags)))
    print("  spider jar: %s" % (spider[:150] if spider else "(无)"))

    # 按 type 分组（0=点播 1=直播 2=轮播 3=py 4=cat）
    bytype = {}
    for s in sites:
        bytype.setdefault(s.get("type"), []).append(s)
    print("  站点类型分布: %s" % {k: len(v) for k, v in sorted(bytype.items(), key=lambda x: str(x[0]))})

    # 地区覆盖统计
    blob = json.dumps(sites, ensure_ascii=False)
    print("  内容覆盖关键词命中:")
    for region, kws in KW.items():
        hits = [k for k in kws if k in blob]
        print("    %-6s %s" % (region, ("✔ " + ",".join(hits)) if hits else "—"))

    # 列出前 40 个站点名
    print("  站点清单（前 45 个）:")
    for s in sites[:45]:
        print("    %-4s t=%-3s %-22s %s" % (s.get("key", "")[:4], s.get("type", "?"),
                                            str(s.get("name", "?"))[:22],
                                            str(s.get("api", s.get("ext", "")))[:60]))
    if len(sites) > 45:
        print("    … 还有 %d 个" % (len(sites) - 45))
    # 全部站点名（紧凑）
    names = [str(s.get("name", "")) for s in sites]
    print("  全部站点名: %s" % " | ".join(names))


for f in sorted(os.listdir(D)):
    if f.endswith(".json"):
        try:
            analyze(os.path.join(D, f))
        except Exception as e:
            print("分析 %s 失败: %s" % (f, e))

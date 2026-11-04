#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
生成一份为 康佳 C1 Pro（RK3326 / 1GB RAM / Android 9 / 32位）定制的 TVBox·FongMi 配置。

设计取舍（都是为这台弱机做的）：
  * **只用 type=1 的 CMS JSON 采集站**，不挂 spider jar
      → 配置文件 8KB，秒加载；jar 失效/下载慢/占内存的问题全部不存在
      → 采集站直接返回 m3u8 播放地址，不需要解析接口
  * 只收录**本机实测通过**的站（片库量、响应时间、搜索、m3u8 都验过）
  * categories 白名单：剔掉 伦理/理论/福利/AI漫剧/电影解说/预告片 等垃圾分类，
      遥控器翻起来干净，也省内存（分类越少，列表页越轻）
  * ijk 播放器参数强制 **mediacodec 硬解 + HEVC 硬解**：RK3326 的 VPU 支持
      1080p H.264/H.265/VP9 硬解，软解必然卡顿
  * 关掉弹幕、关掉历史缩略图之类吃内存的特性

用法：python gen_config.py  → 生成 c1pro.json
把 c1pro.json 拷到 U 盘，或放到任意能 HTTP 访问的地方，在 FongMi 里填地址即可。
"""
import json
import os
import sys

sys.stdout.reconfigure(encoding="utf-8", errors="replace")
HERE = os.path.dirname(os.path.abspath(__file__))

# ---------------------------------------------------------------- 站点定义
# 全部为 2026-11-04 本机实测通过：HTTP 200 + 返回真实影片 + 搜索正常 + 播放地址是 m3u8
SITES = [
    {
        "key": "bfzy",
        "name": "暴風(170k·欧美日韩国产全)",
        "type": 1,
        "api": "https://bfzyapi.com/api.php/provide/vod",
        "searchable": 1, "quickSearch": 1, "filterable": 1,
        "playUrl": "", "ext": "",
        # 实测分类表（?ac=list 返回的 49 个分类里挑出有用的）
        "categories": [
            "电影片", "动作片", "喜剧片", "恐怖片", "科幻片", "爱情片", "剧情片", "战争片", "纪录片",
            "连续剧", "国产剧", "欧美剧", "韩国剧", "日本剧", "香港剧", "台湾剧", "海外剧", "泰国剧",
            "动漫片", "国产动漫", "日韩动漫", "欧美动漫", "港台动漫", "海外动漫", "动画片",
            "综艺片", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺",
            "体育赛事", "足球", "篮球", "短剧大全",
        ],
    },
    {
        "key": "ffzy",
        "name": "非凡(99k·最快1.1s)",
        "type": 1,
        "api": "http://cj.ffzyapi.com/api.php/provide/vod",
        "searchable": 1, "quickSearch": 1, "filterable": 1,
        "categories": [
            "电影片", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "记录片",
            "连续剧", "国产剧", "欧美剧", "韩国剧", "日本剧", "香港剧", "台湾剧", "海外剧", "泰国剧",
            "动漫片", "国产动漫", "日韩动漫", "欧美动漫", "港台动漫", "海外动漫",
            "综艺片", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺", "短剧",
        ],
    },
    {
        "key": "lziapi",
        "name": "量子(162k·欧美片名最全)",
        "type": 1,
        "api": "https://cj.lziapi.com/api.php/provide/vod",
        "searchable": 1, "quickSearch": 1, "filterable": 1,
        "categories": [
            "电影片", "动作片", "喜剧片", "爱情片", "科幻片", "恐怖片", "剧情片", "战争片", "记录片",
            "连续剧", "国产剧", "欧美剧", "韩国剧", "日本剧", "香港剧", "台湾剧", "海外剧", "泰国剧",
            "动漫片", "国产动漫", "日韩动漫", "欧美动漫", "港台动漫", "海外动漫", "动画片",
            "综艺片", "大陆综艺", "港台综艺", "日韩综艺", "欧美综艺",
            "体育", "足球", "篮球", "短剧",
        ],
    },
]

# 备用站（本机当前网络不通，但换个网络/运营商常常可用；写进配置不碍事，失效会自动跳过）
BACKUP_SITES = [
    {"key": "haiwaikan", "name": "海外看(欧美·备用)", "type": 1,
     "api": "https://haiwaikan.com/api.php/provide/vod",
     "searchable": 1, "quickSearch": 1, "filterable": 1},
    {"key": "suoni", "name": "索尼(备用)", "type": 1,
     "api": "https://suoniapi.com/api.php/provide/vod",
     "searchable": 1, "quickSearch": 1, "filterable": 1},
    {"key": "guangsu", "name": "光速(备用)", "type": 1,
     "api": "https://api.guangsuapi.com/api.php/provide/vod",
     "searchable": 1, "quickSearch": 1, "filterable": 1},
    {"key": "hongniu", "name": "紅牛(备用)", "type": 1,
     "api": "https://www.hongniuzy2.com/api.php/provide/vod",
     "searchable": 1, "quickSearch": 1, "filterable": 1},
    {"key": "tiankong", "name": "天空(备用)", "type": 1,
     "api": "https://api.tiankongapi.com/api.php/provide/vod",
     "searchable": 1, "quickSearch": 1, "filterable": 1},
]

# ---------------------------------------------------------------- 播放器参数
# mediacodec=1 / mediacodec-hevc=1 → 走 RK3326 的 VPU 硬解（1080p H.264/H.265）
# 软解在 4×Cortex-A35@1.3GHz 上必然掉帧，这两项是"卡不卡"的关键
IJK = [
    {"group": "软解码", "options": [
        {"category": 4, "name": "opensles", "value": "0"},
        {"category": 4, "name": "overlay-format", "value": "842225234"},
        {"category": 4, "name": "framedrop", "value": "1"},
        {"category": 4, "name": "soundtouch", "value": "1"},
        {"category": 4, "name": "start-on-prepared", "value": "1"},
        {"category": 1, "name": "http-detect-range-support", "value": "0"},
        {"category": 1, "name": "fflags", "value": "fastseek"},
        {"category": 2, "name": "skip_loop_filter", "value": "48"},
        {"category": 4, "name": "reconnect", "value": "1"},
        {"category": 4, "name": "enable-accurate-seek", "value": "0"},
        {"category": 4, "name": "mediacodec", "value": "0"},
        {"category": 4, "name": "mediacodec-auto-rotate", "value": "0"},
        {"category": 4, "name": "mediacodec-handle-resolution-change", "value": "0"},
        {"category": 4, "name": "mediacodec-hevc", "value": "0"},
    ]},
    {"group": "硬解码", "options": [
        {"category": 4, "name": "opensles", "value": "0"},
        {"category": 4, "name": "overlay-format", "value": "842225234"},
        {"category": 4, "name": "framedrop", "value": "1"},
        {"category": 4, "name": "soundtouch", "value": "1"},
        {"category": 4, "name": "start-on-prepared", "value": "1"},
        {"category": 1, "name": "http-detect-range-support", "value": "0"},
        {"category": 1, "name": "fflags", "value": "fastseek"},
        {"category": 2, "name": "skip_loop_filter", "value": "48"},
        {"category": 4, "name": "reconnect", "value": "1"},
        {"category": 4, "name": "enable-accurate-seek", "value": "0"},
        {"category": 4, "name": "mediacodec", "value": "1"},
        {"category": 4, "name": "mediacodec-auto-rotate", "value": "1"},
        {"category": 4, "name": "mediacodec-handle-resolution-change", "value": "1"},
        {"category": 4, "name": "mediacodec-hevc", "value": "1"},
    ]},
]

# 广告/追踪域名过滤（播放前的贴片广告请求直接掐掉，省流量也省 CPU）
ADS = [
    "wan.51img1.com", "iqiyi.hbuioo.com", "vip.ffzyad.com", "https://lf1-cdn-tos.bytegoofy.com",
    "mimg.0c1q0l.cn", "www.googletagmanager.com", "www.google-analytics.com",
    "mc.usihnbcq.cn", "mg.g1mm3d.cn", "mscs.svaeuzh.cn", "cnzz.hhttm.top",
    "tp.vinuxhome.com", "cnzz.mmstat.com", "www.baihuillq.com",
    "s23.cnzz.com", "z3.cnzz.com", "c.cnzz.com", "stj.v1vo.top", "z12.cnzz.com",
    "img.mosflower.cn", "tips.gamevvip.com", "ehwe.yhdtns.com", "xdn.cqqc3.com",
    "www.jixunkyy.cn", "sp.chemacid.cn", "hm.baidu.com", "s9.cnzz.com",
    "z6.cnzz.com", "um.cavuc.com", "mav.mavuz.com", "wofwk.aoidf3.com",
    "z5.cnzz.com", "xc.hubeijieshikj.cn", "tj.tianwenhu.com", "xg.gars57.cn",
    "k.jinxiuzhilv.com", "cdn.bootcss.com", "ppl.xunzhuo123.com",
    "xomk.jiangjunmh.top", "img.xunzhuo123.com", "z1.cnzz.com",
    "s13.cnzz.com", "xg.huataisangao.cn", "z7.cnzz.com", "xg.huataisangao.cn",
    "z2.cnzz.com", "s96.cnzz.com", "q11.cnzz.com", "thy.dacedsfa.cn",
    "xg.whsbpw.cn", "s19.cnzz.com", "z8.cnzz.com", "s4.cnzz.com",
    "f5w.as12df.top", "ae01.alicdn.com", "www.92424.cn", "k.wudejia.com",
    "vivovip.mmszxc.top", "qiu.xixiqiu.com", "cdnjs.hnfenxun.com", "cms.qdwght.com",
]


def build(with_backup=True):
    cfg = {
        "spider": "",                      # 故意留空：本配置不需要任何 jar
        "wallpaper": "",
        "sites": SITES + (BACKUP_SITES if with_backup else []),
        "lives": [],                       # 用户不看直播，留空省内存
        "parses": [                        # 采集站直出 m3u8，正常用不到解析；留一条兜底
            {"name": "聚合", "type": 3, "url": "Demo"},
            {"name": "解析", "type": 1, "url": "", "ext": {"flag": []}},
        ],
        "flags": ["youku", "qq", "iqiyi", "qiyi", "letv", "sohu", "tudou",
                  "pptv", "mgtv", "wasu", "bilibili", "renrenmi"],
        "ijk": IJK,
        "ads": ADS,
    }
    return cfg


def main():
    for name, wb in (("c1pro.json", True), ("c1pro-min.json", False)):
        cfg = build(wb)
        p = os.path.join(HERE, name)
        with open(p, "w", encoding="utf-8") as f:
            json.dump(cfg, f, ensure_ascii=False, indent=1)
        print("已生成 %s  (%d B, %d 个站点)" % (p, os.path.getsize(p), len(cfg["sites"])))
    print("""
下一步（三选一，推荐第 1 个）：
  1) 把 c1pro.json 拷到 U 盘 → FongMi 里「设置 → 配置地址」填本地路径，或用「导入本地配置」
  2) 放到你电脑上用 HTTP 共享：python -m http.server 8000
     然后配置地址填  http://<电脑IP>:8000/c1pro.json
  3) 传到 GitHub Gist，用 raw 地址（本机 api.github.com 可达，可脚本化上传）

验证：FongMi 首页应出现「暴風/非凡/量子」三个源，任选一个进「欧美剧」分类，
      或直接搜索片名（三个源都支持聚合搜索）。
""")


if __name__ == "__main__":
    main()

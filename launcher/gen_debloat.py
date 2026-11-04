#!/usr/bin/env python3
# -*- coding: utf-8 -*-
"""
把 C1Pro Key 的 packages.json 转成 cleanyourtv 的 debloat.txt（+ tv.json / config.json）。

为什么需要它：cleanyourtv 有 434 个机型清单，**没有康佳 / SAIER / YIUI / C1 Pro**，
所以必须自己生成一份。格式严格照 examples/magcubic-hy300-pro/debloat.txt（同为 RK 系投影仪）。

安全设计（这是重点，不是保守）：
  * **A 类 安全禁用**：AOSP 通用且明确无用的（计算器/音乐/egg/htmlviewer/打印/网页屏保/壁纸备份…）
      —— 只有设备上真的存在才写进去
  * **B 类 疑似广告/推荐/统计/商店**：按包名特征匹配，**默认注释掉**，要人逐个确认后取消注释
  * **C 类 厂商包**（yiui / konka / saier / rk / rockchip / cvte …）：**绝不自动列入禁用**，
      单独一节列出让人判断 —— 这些包里往往就有设置页、桌面、对焦/梯形校正服务，
      禁错了投影仪直接变砖或失去画面校正能力
  * **D 类 白名单保护**：明确列出保留原因（投影仪设置、HDMI 信源、对焦/梯形校正、
      输入法、Wi-Fi/蓝牙、编解码、固件更新、工厂测试、C1Pro Key 自身、原厂桌面）
  * 全部是 **disable 不是 uninstall**，`restore.sh` 可一键还原

用法：
    python agent.py --host <IP> --token <tok> packages_json > packages.json
    python gen_debloat.py packages.json -o examples/konka-c1pro-rk3326
    # 或直接读 U 盘报告里的 packages.txt / report.json
"""
import argparse
import json
import os
import re
import sys

try:
    sys.stdout.reconfigure(encoding="utf-8", errors="replace")
except Exception:
    pass

# ---------------------------------------------------------------- A 类：安全禁用
# AOSP 通用、明确无用、禁掉不影响任何核心功能。只有设备上存在才会写进 debloat.txt。
SAFE_DISABLE = [
    ("com.android.calculator2", "计算器（投影仪上用不到）"),
    ("com.android.music", "系统音乐播放器"),
    ("com.android.egg", "Android 彩蛋"),
    ("com.android.htmlviewer", "HTML 查看器"),
    ("com.android.printspooler", "打印后台"),
    ("com.android.bips", "默认打印服务"),
    ("com.android.printservice.recommendation", "打印服务推荐"),
    ("com.android.dreams.web", "网页屏保"),
    ("com.android.dreams.phototable", "照片屏保"),
    ("com.android.wallpaperbackup", "壁纸备份"),
    ("com.android.gallery3d", "系统相册"),
    ("com.android.email", "系统邮件"),
    ("com.android.exchange", "Exchange 同步"),
    ("com.android.calendar", "系统日历"),
    ("com.android.browser", "系统浏览器（AOSP Browser，非 Chrome）"),
    ("com.android.noisefield", "噪声场测试"),
    ("com.android.proxyhandler", "代理处理（不用代理时可禁）"),
    ("com.android.simappdialog", "SIM 卡应用对话框（无 SIM）"),
    ("com.android.traceur", "系统跟踪（开发者用，平时可禁）"),
    ("com.android.bookmarkprovider", "书签提供器"),
    ("com.android.magazines", "杂志锁屏"),
    ("com.android.partnerbrowsercustomizations", "浏览器定制"),
]

# ---------------------------------------------------------------- B 类：疑似广告/推荐/统计/商店
# 按包名特征匹配。**默认注释掉**，需人工确认。
SUSPECT_PATTERNS = [
    # 段锚定 + 允许后缀：`com.yiui.advertise` 要能命中，但 `com.foo.adapter` 不能误判
    (r"(?i)(^|\.)(ad|ads|adv|advert|advertis|advertise|advertisement|advertising|"
     r"adservice|adservices|admanager|admob|adsdk|adview|union|alliance|sponsor|promo)\w*(\.|$)", "广告"),
    (r"(?i)(recommend|suggestion|splash|popup|promote|promotion|marketing)", "推荐/开屏/弹窗"),
    (r"(?i)(^|\.)(push|notification|msgcenter|notice)\w*(\.|$)", "推送"),
    (r"(?i)(appstore|app_store|market|store|shop|mall|payment|wallet|vip|member)", "商店/支付/会员"),
    (r"(?i)(statistic|stats|analytics|telemetry|report|trace|monitor|bugreport|feedback|"
     r"survey|logcollect|datacollect)", "统计/上报"),
    (r"(?i)(assistant|voice|speech|bixby|xiaoai|xiaoyi)", "语音助手（不用则可禁）"),
    (r"(?i)(news|weather|karaoke|ktv|shortvideo|gamecenter)", "预装内容应用"),
    (r"(?i)(upgrade|selfupdate|appupdate)(?!.*input)", "应用更新（禁掉可防它把预装装回来）"),
]

# ---------------------------------------------------------------- D 类：白名单（绝不禁用）
# 命中任一模式的包一律保留，并在 debloat.txt 里写明原因。
#
# ⚠️ 短词一律用段锚定 `(\.|^)xxx(\.|$)` 或 `\w*` 明确后缀，**不能用裸子串**：
#    实测踩过的坑 —— 裸 `play` 会命中 `mediaplayer` 和 `display`（把预装视频应用误保护）；
#    裸 `ime` 命中 `time`/`runtime`/`timer`；裸 `cast` 命中 `broadcast`/`podcast`；
#    裸 `led` 命中 `enabled`；裸 `motor` 命中 `motorola`；裸 `light` 命中 `highlight`。
#    白名单误判的方向是"漏掉该禁的"，虽然不会弄坏设备，但会让清单失去价值。
PROTECT = [
    (r"^android$", "Android 框架本体"),
    (r"(?i)^com\.android\.(settings|tv\.settings|systemui|packageinstaller|shell|documentsui|"
     r"providers\..+|externalstorage|inputdevices|keychain|certinstaller|ons|"
     r"permissioncontroller|role|extservices|extshared|localtransport|servertelecom|"
     r"bluetooth|bluetoothmidiservice|wifi|connectivity|networkstack|captiveportallogin|"
     r"cellbroadcastreceiver|emergencyinfo|intentresolver|media|mediaserver|"
     r"tv|dreams\.basic|backup|location|wallpaper|companiondevicemanager)$",
     "AOSP 核心（设置/SystemUI/包安装/文档/权限/蓝牙/Wi-Fi/网络/媒体）"),
    (r"(?i)(^|\.)(settings?|setting|tvsettings)(\.|$)",
     "设置应用（投影仪的 Wi-Fi/画面/对焦/梯形校正入口，禁了就调不了机器）"),
    (r"(?i)(tvinput|hdmi|droidlogic|inputservice|passthrough|avinput|(^|\.)source(\.|$))",
     "HDMI/信源输入服务（禁了 HDMI 就没画面）"),
    (r"(?i)(keystone|trapezoid|autofocus|projector|(^|\.)focus(\.|$)|(^|\.)lens(\.|$)|"
     r"(^|\.)lamp(\.|$)|(^|\.)led(\.|$)|ledlight|(^|\.)tof(\.|$)|(^|\.)gyro(\.|$)|"
     r"accelerometer|calibrat|optical|(^|\.)zoom(\.|$)|focusmotor|screenadjust|geometry)",
     "投影仪光学/对焦/梯形校正/传感器（禁了画面会歪、糊、无法对焦）"),
    (r"(?i)((^|\.)ime(\.|$)|inputmethod|keyboard|(^|\.)latin(\.|$)|pinyin|sogou|iflytek|"
     r"(^|\.)tts(\.|$)|texttospeech|speechservice)",
     "输入法/语音输入（禁了没法搜索）"),
    (r"(?i)(wifi|wlan|bluetooth|(^|\.)bt(\.|$)|(^|\.)netd(\.|$)|network|connectivity|dhcp|"
     r"pppoe|ethernet|hotspot|miracast|(^|\.)wfd(\.|$)|dlna|upnp|(^|\.)cast(\.|$)|"
     r"chromecast|googlecast|mediacast|mediarouter|airplay|lelink|hpplay)",
     "网络/无线/投屏（禁了断网或不能投屏）"),
    (r"(?i)(audio|sound|(^|\.)amp(\.|$)|equalizer|volume|alsa|tinyalsa|dolby|"
     r"(^|\.)dts(\.|$)|speaker)", "音频"),
    (r"(?i)(display|graphics|opengl|(^|\.)gpu(\.|$)|(^|\.)mali(\.|$)|hwcomposer|"
     r"surfaceflinger|screen|brightness|(^|\.)color(\.|$)|colormanagement|(^|\.)hdr(\.|$)|"
     r"panel|backlight)", "显示/图形"),
    # 媒体保护**只限系统框架**，不能宽到匹配任意含 video/player 的包 ——
    # 否则 com.sohu.sohuvideo / com.cloudtv.mediaplayer 这类预装内容应用会被误保护，
    # 而它们恰恰是最该禁的（占内存 + 带广告 + 有开机自启）。
    (r"(?i)(^com\.android\.media|mediaserver|mediacodec|stagefright|mediaextractor|"
     r"mediametrics|mediaprovider|mediarecommendations|mediacodec|"
     r"codec2|(^|\.)omx(\.|$)|(^|\.)drm(\.|$)|widevine)",
     "系统媒体框架/编解码/DRM（禁了放不了片）"),
    (r"(?i)(power|(^|\.)sleep(\.|$)|(^|\.)wake(\.|$)|standby|suspend|battery|thermal|"
     r"(^|\.)fan(\.|$)|fancontrol|temperature)", "电源/温控/风扇"),
    (r"(?i)(keyguard|lockscreen|security|keystore|credential|(^|\.)auth(\.|$)|"
     r"authentication|authservice)", "锁屏/安全/密钥"),
    (r"(?i)(recovery|(^|\.)updater(\.|$)|rockchip\.update|softwinner\.update|otaupdate|"
     r"systemupdate|firmware|selfupdate)", "固件更新/恢复（保留：万一要救砖）"),
    (r"(?i)(factory|factorytest|(^|\.)ftm(\.|$)|hwtest|burnin|(^|\.)aging(\.|$)|engineer|"
     r"testmode|backdoor|servicemenu|adbdebug|usbdebug|develop|(^|\.)diag(\.|$)|"
     r"diagnostic|selftest)",
     "工厂/工程测试（不启动就不占资源，禁掉反而可能挡住工厂菜单这条 ADB 后路）"),
    (r"(?i)(launcher|(^|\.)home(\.|$)|desktop|tvhome|leanbacklauncher|recents|taskmanager)",
     "桌面/最近任务（原厂桌面要保留 enabled，靠 set-home-activity 或 HomeKeyService 接管）"),
    (r"^com\.c1pro\.key$", "C1Pro Key 自身（禁了三个出口全断且无法远程恢复）"),
    (r"^com\.gathin\.tvhome$", "cleanyourtv launcher 自身"),
    # 裸 `play` 会命中 display/mediaplayer，必须限定成 Google Play 相关
    (r"(?i)(google\.android\.gsf|google\.android\.gms|gsf\.login|(^|\.)gms(\.|$)|"
     r"(^|\.)gsf(\.|$)|playstore|play\.store|google\.play|gmscore)",
     "Google 服务框架（有则保留，很多应用依赖）"),
    (r"(?i)(crash|(^|\.)anr(\.|$)|tombstone|dropbox|rescue|safemode)", "崩溃/救援（保留，出事才有日志）"),
    (r"(?i)(usb|storage|sdcard|(^|\.)mtp(\.|$)|(^|\.)ptp(\.|$)|massstorage|filemanager|"
     r"explorer)", "USB/存储/文件管理（U 盘装 APK、读报告都靠它）"),
    (r"(?i)(remote|(^|\.)rcu(\.|$)|infrared|(^|\.)ir(\.|$)|(^|\.)cec(\.|$)|hdmicec)",
     "遥控器/红外/CEC"),
    (r"(?i)((^|\.)time(\.|$)|timezone|(^|\.)ntp(\.|$)|alarm|clock|"
     r"calendar.*provider|contacts.*provider)", "时间/闹钟/联系人提供器"),
    (r"(?i)(accessibility|talkback|screenreader)", "无障碍（HomeKeyService 依赖它）"),
]

# 厂商包前缀：C 类，只列不禁
VENDOR_HINTS = ["yiui", "konka", "saier", "skyworth", "coocaa", "cvte", "rockchip", "rk",
                "changhong", "haier", "hisense", "tcl", "xiaomi", "mitv", "dangbei",
                "gaozhi", "jiqi", "wandoujia", "baidu", "tencent", "alibaba", "ali",
                "huawei", "honor", "oppo", "vivo", "meizu", "letv", "mgtv", "iqiyi",
                "youku", "sohu", "netease", "sina", "jd", "meituan", "cloudtv"]

# 我们自己要装的应用：**完全不出现在清单里**（连 D 类都不列，避免误操作）
OUR_APPS = {
    "com.c1pro.key": "C1Pro Key（自研中枢）",
    "com.gathin.tvhome": "cleanyourtv launcher（本桌面）",
    "com.fongmi.android.tv": "FongMi/TV（点播播放器）",
    "com.weekd.miracastreceiver": "MiracastReceiver（投屏接收）",
    "io.leancast": "LeanCast（DLNA 接收，备用）",
    "io.github.jqssun.airplay": "AirPlay Server（可选）",
    "li.songe.gkd": "GKD（注意：无 armeabi-v7a，本机装不上）",
}

# 明确的第三方内容/视频应用（预装全家桶）：即使含 video/player 字样也归 B 类，不进白名单
CONTENT_APPS = re.compile(
    r"(?i)(sohu|iqiyi|qiyi|youku|tudou|letv|mgtv|mango|baiduvideo|tencentvideo|qqtv|"
    r"kuaishou|douyin|tiktok|bilibili|acfun|cloudtv|wasu|besstv|bestv|tvhome\.video|"
    r"yingyonghui|dangbei\.market|shenqi|yingshi|dianshijia|taojin|shuqi|yuedu|changba|"
    r"quanmin|longzhu|huya|douyu|panda)"
)


def load(path):
    with open(path, "rb") as f:
        raw = f.read().decode("utf-8", "replace").lstrip("\ufeff")
    j = json.loads(raw)
    # 支持三种输入：packages.json 数组 / report.json 里的 packages 段 / {"packages":[...]}
    if isinstance(j, dict):
        for k in ("packages", "packagesJson", "data"):
            if k in j:
                j = j[k]
                break
    if isinstance(j, dict) and "packages" in j:
        j = j["packages"]
    if not isinstance(j, list):
        raise SystemExit("无法从 %s 解析出包列表（期望 JSON 数组）" % path)
    out = []
    for it in j:
        if isinstance(it, str):
            out.append({"pkg": it, "version": "", "system": False, "enabled": True, "path": ""})
        elif isinstance(it, dict) and it.get("pkg"):
            out.append(it)
    return out


def protect_reason(pkg):
    for pat, why in PROTECT:
        if re.search(pat, pkg):
            return why
    return None


def suspect_reason(pkg):
    hits = []
    for pat, tag in SUSPECT_PATTERNS:
        if re.search(pat, pkg):
            hits.append(tag)
    return "/".join(hits) if hits else None


def is_vendor(pkg):
    low = pkg.lower()
    return any(h in low for h in VENDOR_HINTS)


def classify(pkgs):
    """
    分类优先级（顺序很重要，错了会禁掉关键服务或漏掉广告包）：
      0. OUR_APPS      → 完全排除，连清单都不进（我们自己要装的应用）
      1. A 类显式名单   → 手工核对过的 AOSP 通用无用包，显式名单优先于模式匹配
      2. PROTECT 白名单 → D 类，绝不禁（光学/对焦/梯形校正/HDMI/设置/桌面/输入法/网络/
                          系统媒体框架/电源/安全/固件更新/工厂测试）
      3. CONTENT_APPS 或 SUSPECT_PATTERNS → B 类（**即使是厂商包也进 B**：
                          com.yiui.advertise / com.konka.appstore 这种明显广告商店包
                          不该因为厂商前缀就被降级到"人工判断"里藏着）
      4. 其余厂商包 / 未分类 → C 类，必须人工判断
    """
    safe_names = {n: why for n, why in SAFE_DISABLE}
    a, b, c, d, ours = [], [], [], [], []
    for p in pkgs:
        name = p["pkg"]
        if name in OUR_APPS:
            ours.append((p, OUR_APPS[name]))
            continue
        if name in safe_names:
            a.append((p, safe_names[name]))
            continue
        why = protect_reason(name)
        if why:
            d.append((p, why))
            continue
        if CONTENT_APPS.search(name):
            b.append((p, "预装第三方内容应用"))
            continue
        s = suspect_reason(name)
        if s:
            b.append((p, s))
            continue
        c.append((p, "厂商包" if is_vendor(name) else "未分类"))
    return a, b, c, d, ours


def main():
    ap = argparse.ArgumentParser(description="packages.json -> cleanyourtv debloat.txt")
    ap.add_argument("packages", help="C1Pro Key 的 packages.json（agent.py packages_json 的输出）")
    ap.add_argument("-o", "--outdir", default="konka-c1pro-rk3326", help="输出目录")
    ap.add_argument("--tv", default="Konka C1 Pro projector (RK3326, 32-bit, YIUI)")
    ap.add_argument("--os", default="Android 9", dest="osver")
    ap.add_argument("--brand", default="Konka")
    ap.add_argument("--stock-launcher", default="", help="原厂桌面包名（若已知，写进 Kept on purpose）")
    ap.add_argument("--dock", default="com.fongmi.android.tv,com.weekd.miracastreceiver,com.c1pro.key",
                    help="config.json 的 dock_apps，逗号分隔")
    a = ap.parse_args()

    pkgs = load(a.packages)
    print("读入 %d 个包" % len(pkgs))

    a_list, b_list, c_list, d_list, ours = classify(pkgs)
    print("排除我们自己的应用 %d 个: %s" % (len(ours), ", ".join(p["pkg"] for p, _ in ours) or "无"))

    os.makedirs(a.outdir, exist_ok=True)

    # ---------------- debloat.txt ----------------
    L = []
    L.append("# %s, %s (SDK 28)" % (a.tv, a.osver))
    L.append("# 由 gen_debloat.py 从 C1Pro Key 的 packages.json 自动生成 —— "
             "**这是候选清单，不是已验证清单**。")
    L.append("# cleanyourtv 的 434 个 examples 里没有康佳/SAIER/YIUI，所以本机必须自己定。")
    L.append("#")
    L.append("# Apply:   TV_HOST=<投影仪IP> tools/disable.sh examples/konka-c1pro-rk3326/debloat.txt")
    L.append("# Undo:    TV_HOST=<投影仪IP> tools/restore.sh examples/konka-c1pro-rk3326/debloat.txt")
    L.append("# 或用 C1Pro Key（不需要在电脑上装 Python 依赖）：")
    L.append("#   python agent.py --host <IP> --token <tok> disable <包名>")
    L.append("#   python agent.py --host <IP> --token <tok> enable  <包名>")
    L.append("#")
    L.append("# 全部是 DISABLED（pm disable-user），不是卸载，restore 可一键还原。")
    L.append("#")
    L.append("# ── 使用步骤（重要）──")
    L.append("# 1) 先只启用下面【A 类】，跑一遍，重启，确认画面/对焦/梯形校正/HDMI/Wi-Fi 都正常")
    L.append("# 2) 再从【B 类】里逐个取消注释，每取消一个就重启验证一次")
    L.append("# 3) 【C 类】是厂商包和未分类包，**必须人工判断**，不要整段启用")
    L.append("# 4) 【D 类】是白名单，永远不要禁")
    L.append("#")
    L.append("# Kept on purpose（保留原因见文件末尾的白名单清单）:")
    if a.stock_launcher:
        L.append("# - %s: 原厂桌面。**保持 enabled**，靠 `cmd package set-home-activity` 或" % a.stock_launcher)
        L.append("#   launcher 自带的 HomeKeyService(stock_home_redirect) 接管 Home —— 这条路可逆。")
        L.append("#   Redmi Projector Lite(CVTE ROM) 的实测记录显示：某些国产固件会 force-stop 新桌面，")
        L.append("#   那种情况下才需要禁用原厂桌面，且要先确认能重启回新桌面。")
    else:
        L.append("# - 原厂桌面（包名待确认，见 C 类里标 launcher/home 的项）：保持 enabled，")
        L.append("#   靠 set-home-activity 或 HomeKeyService 接管。国产固件可能 force-stop 新桌面，")
        L.append("#   那时才需要禁用原厂桌面。")
    L.append("# - 投影仪自身设置（Wi-Fi / 画面 / 对焦 / 梯形校正）：禁了就调不了机器")
    L.append("# - HDMI / 信源输入服务：禁了 HDMI 没画面")
    L.append("# - 固件更新与工厂/工程测试包：不启动就不占资源，且工厂菜单是 ADB 的后路之一")
    L.append("# - com.c1pro.key：禁了屏幕/U盘/HTTP 三个出口全断，且无法远程恢复")
    L.append("")

    L.append("# ══════════ A 类：安全禁用（AOSP 通用、明确无用）══════════")
    L.append("# 这一节可以直接启用。设备上实际存在 %d 个。" % len(a_list))
    if a_list:
        for p, why in a_list:
            L.append("%-46s # %s" % (p["pkg"], why))
    else:
        L.append("# （设备上没找到任何 A 类包 —— 说明厂商已经删过，或包名不同）")
    L.append("")

    L.append("# ══════════ B 类：疑似广告/推荐/统计/商店（默认注释，逐个确认）══════════")
    L.append("# 命中 %d 个。**每次只取消注释一个**，重启验证后再下一个。" % len(b_list))
    for p, why in b_list:
        L.append("# %-44s # [%s] v%s%s" % (p["pkg"], why, p.get("version") or "?",
                                            "" if p.get("system") else "  (用户应用)"))
    if not b_list:
        L.append("# （无）")
    L.append("")

    L.append("# ══════════ C 类：厂商包 / 未分类（必须人工判断，绝不自动禁）══════════")
    L.append("# 命中 %d 个。这些包里往往就有设置页、桌面、对焦/梯形校正服务。" % len(c_list))
    L.append("# 判断方法：")
    L.append("#   python agent.py --host <IP> --token <tok> exec \"dumpsys package <包名> | head -40\"")
    L.append("#   python agent.py --host <IP> --token <tok> state      # 看当前前台 Activity 是谁")
    L.append("# 标了 [launcher/home] 的就是桌面候选；标了 [settings] 的是设置页 —— 都别禁。")
    for p, why in c_list:
        tag = []
        if re.search(r"(?i)(launcher|home|desktop)", p["pkg"]):
            tag.append("launcher/home")
        if re.search(r"(?i)setting", p["pkg"]):
            tag.append("settings")
        if re.search(r"(?i)(keystone|focus|projector|lens|lamp|tof)", p["pkg"]):
            tag.append("光学/对焦")
        if re.search(r"(?i)(tvinput|hdmi|source)", p["pkg"]):
            tag.append("HDMI信源")
        if re.search(r"(?i)(update|ota|upgrade)", p["pkg"]):
            tag.append("更新")
        if re.search(r"(?i)(factory|test|engineer)", p["pkg"]):
            tag.append("工厂测试")
        tags = (" [" + ",".join(tag) + "]") if tag else ""
        L.append("# %-44s # %s%s v%s" % (p["pkg"], why, tags, p.get("version") or "?"))
    L.append("")

    L.append("# ══════════ D 类：白名单（永远不要禁）══════════")
    L.append("# 命中 %d 个，列出保留原因，便于复核。" % len(d_list))
    for p, why in d_list:
        L.append("# %-44s # 保留：%s" % (p["pkg"], why))
    L.append("")

    if ours:
        L.append("# ══════════ 我们自己的应用（已从清单排除，不参与任何禁用）══════════")
        for p, why in ours:
            L.append("# %-44s # %s v%s" % (p["pkg"], why, p.get("version") or "?"))
        L.append("")

    with open(os.path.join(a.outdir, "debloat.txt"), "w", encoding="utf-8", newline="\n") as f:
        f.write("\n".join(L))

    # ---------------- tv.json ----------------
    tv = {
        "tv": a.tv,
        "os": a.osver,
        "brand": a.brand,
        "notes": (
            "由 gen_debloat.py 从 C1Pro Key 的 packages.json 生成，**未经实机验证**。"
            "A 类 %d 个（AOSP 通用无用包）可直接禁；B 类 %d 个疑似广告/推荐/统计/商店，默认注释需逐个确认；"
            "C 类 %d 个厂商包/未分类，必须人工判断（可能含设置页、桌面、对焦与梯形校正服务）；"
            "D 类 %d 个白名单永不禁。全部用 pm disable-user，restore.sh 可还原。"
            "原厂桌面保持 enabled，靠 set-home-activity 或 HomeKeyService 接管；"
            "国产固件（参考 Redmi Projector Lite 的 CVTE ROM 记录）可能 force-stop 新桌面，"
            "那种情况才需要禁用原厂桌面。"
            % (len(a_list), len(b_list), len(c_list), len(d_list))
        ),
    }
    with open(os.path.join(a.outdir, "tv.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(tv, f, ensure_ascii=False, indent=2)
        f.write("\n")

    # ---------------- config.json ----------------
    cfg = {
        "dock_apps": [x.strip() for x in a.dock.split(",") if x.strip()],
        "hidden_apps": [],
        "columns": 4,
        "wallpaper": False,
    }
    with open(os.path.join(a.outdir, "config.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(cfg, f, ensure_ascii=False, indent=2)
        f.write("\n")

    print("")
    print("已生成到 %s/" % a.outdir)
    print("  debloat.txt   A类 %d（可直接禁） / B类 %d（注释待确认） / C类 %d（人工判断） / D类 %d（白名单）"
          % (len(a_list), len(b_list), len(c_list), len(d_list)))
    print("  tv.json       机型元数据")
    print("  config.json   dock: %s" % ", ".join(cfg["dock_apps"]))
    print("")
    print("下一步：")
    print("  1) 先看 C 类，找出哪个是原厂桌面（标了 [launcher/home]）和哪个是设置页（[settings]）")
    print("  2) 只启用 A 类，跑 tools/disable.sh 或用 agent.py disable，重启验证")
    print("  3) B 类逐个取消注释，每次重启验证")


if __name__ == "__main__":
    main()

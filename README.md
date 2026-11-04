# 康佳 C1 Pro 投影仪 · 完整攻坚记录与产物

> 设备：**康佳 KONKA C1 Pro** 投影仪 · RK3326（4×Cortex-A35 @1.3GHz，Mali-G31 MP2，**32 位 armeabi-v7a**）· Android 9 / API 28 · 内核 4.4.138 · 定制 YIUI · 固件 `RK3326_SAIER_ZTW381_C1PRO_YIUI_KANGJIA` · 系统 V1.0.03-3
> 构建标签 `rk3326_32bit-user 9.0 OC 093242 test-keys` ← **`test-keys` 是整个方案的突破口**
> 记录时间：2026-11-04

私人仓库，未脱敏（含设备 MAC、内网信息、实测原始数据）。

---

## 👉 先读 [`docs/00-全过程复盘-顺畅事项与坑.md`](docs/00-全过程复盘-顺畅事项与坑.md)

**52 条确切错误信息 + 确切修法**，不是泛泛而谈：网络与下载 11 条 · Windows/PowerShell 10 条 · Android 构建 5 条 · 自研代码 18 条 · 精简清单分类 4 条 · 我犯的判断错误 4 条。外加极端情况的已覆盖/未覆盖清单。

---

## 这个仓库解决什么问题

一台**没有开发者选项、ADB 被隐藏、只有遥控器**的廉价投影仪，怎么让电脑上的 agent 无线接管它：
侦察系统 → 打开隐藏 ADB → 精简去广告 → 换桌面 → 看片 → 投屏 → 镜像远控。

**结论先行**：不换系统（无公开固件 + 显示链路私有 blob，刷坏不可恢复），走「精简 + 装对的应用」。

---

## 目录

```
├── docs/                     七份文档（00-全过程复盘 → 调研 → 方案 → 使用 → 片源 → launcher）
├── c1prokey/                 ⭐ 自研中枢 APK：源码 + 离线构建流水线 + 测试
├── launcher/                 cleanyourtv launcher 的弱机定制编译（脚本 + 补丁 + 精简清单生成器）
├── apk/                      全部 APK 产物（自研 4 个 + 第三方 4 个）
├── config/                   TVBox/FongMi 片源配置
├── tvbox-research/           片源实测：脚本 + 原始数据（58 条多仓线路、16 个采集站）
├── tools-dl/                 scrcpy v5.0.1 win64（镜像远控，Apache-2.0）
├── 全流程.ps1                ⭐ 一键 8 阶段流水线（带安全门：分批精简 + 每批重启验证）
├── 回滚.ps1                  ⭐ 一键回滚（三模式自动降级，含设备不可达时的人工救援步骤）
└── push-all.ps1              间歇性链路下的分批推送脚本
```

---

## 快速开始

```powershell
# 第 1 次：只验证能不能装上 + ADB 能不能开，不动系统
powershell -ExecutionPolicy Bypass -File 全流程.ps1 -Stage adb

# 看能力体检结果（platformIsAospTestkey / 精简可行性）后再往下

powershell -ExecutionPolicy Bypass -File 全流程.ps1 -Stage debloat    # 只禁 A 类，带重启验证
powershell -ExecutionPolicy Bypass -File 全流程.ps1 -Stage launcher   # 换桌面
powershell -ExecutionPolicy Bypass -File 全流程.ps1                   # 全流程

# 出问题时
powershell -ExecutionPolicy Bypass -File 回滚.ps1
```

`-DryRun` 只打印计划不写设备；`-Stage` 可分段执行。

---

## 一、自研 C1Pro Key（`c1prokey/`）

**119 KB / 91 个类 / 7,646 行 Java / 纯 Java 无 native / 零第三方依赖**，用 **android-28.jar 编译**（任何 API 29+ 调用在编译期就报错，不会到设备上才 `NoSuchMethodError`）。

核心思路：构建标签是 `test-keys` → 固件很可能用 **AOSP 公开 platform testkey** 签名 → 用 `platform.pk8`/`platform.x509.pem` 签的 APK 能拿到 19 项 signature 权限（`WRITE_SECURE_SETTINGS`、`INJECT_EVENTS`、`INSTALL_PACKAGES`、`READ_FRAME_BUFFER`、`READ_LOGS`、`DUMP`、`REBOOT`…）→ **不需要 ADB 就能翻开 `Settings.Global.adb_enabled`**。

| 能力 | 实现 |
|---|---|
| **三条独立信息出口** | ① 局域网（HTTP 8787 + UDP 信标 8788 + mDNS）② U 盘（`getExternalFilesDirs()` 返回所有已挂载卷的 app 私有目录，**API 28 上不需要任何存储权限**）③ 屏幕（22 个板块自动翻页，手机录像即可带走全部信息） |
| **18 项侦察** | build / certs（平台+OTA 证书指纹比对 AOSP testkey）/ selinux / props / adbState / listenPorts / perms / binaries / initRc / components（工程页靶子）/ packages / hardware / network / storage / mounts / **hdmi** / **cast** / verdict |
| **7 条开 ADB 尝试** | Settings.Global → SystemProperties 反射 → exec setprop → settings 命令 → su（三种调用形式）→ cmd adb 探测 → A7 厂商属性扫描（仅 `?aggressive=1`，会先记原值、可回滚） |
| **成功判据两层** | ① 端口 LISTEN（`/proc/net/tcp` 解析 + 127.0.0.1 主动 connect 双判据）② **ADB 协议握手**（发 `A_CNXN`，对端回 `A_CNXN`/`A_AUTH` 才算真的是 adbd，防别的服务占 5555 造成误判） |
| **67 个 HTTP 路由** | 截屏三级降级、MJPEG 推流、输入注入三级降级、静默装卸/冻结、logcat/dumpsys、文件读写、OTA 验签与刷入、分区 dd 备份、HDMI 切换、去广告 DNS、**内置片源配置服务**、**播放器配置推送**、**HOME 管理** |
| **默认强制令牌** | 首次启动随机生成 18 位十六进制并持久化，只显示在屏幕与 UDP 广播里 |

**红线（写进代码与文档）**：不碰 `boot`/`loader`/`uboot`/`misc`/`userdata`；备份到 `/data/c1pro-backup` 且只**新增** `/system` 下的文件；`ota_install`/`backup` 需要 `confirm=YES-I-UNDERSTAND`；自动点击有危险词熔断；5555/8787 仅限局域网绝不端口转发；`disable`/`uninstall` 对自身包名硬拒绝。

**质量**：经过一轮子代理对抗性审查（**86 条问题，13 条严重**，全部修掉）+ 16 项独立解析单元测试 + **94 项离线自测全通过**。详见复盘文档 §6。

---

## 二、cleanyourtv launcher 弱机定制编译（`launcher/`）

上游 [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv)（51,586 stars）的 `launcher/`，versionCode 12 / versionName 3.3。

**它不是 ROM，是桌面**：上游文档原话「A small native home screen for Android TV: **about 572 KB**, plain Java, **built for TVs with 1 GB of RAM**. **No blur, no video, no network permission, no background services.**」

编译产物两个变体，各 **588,129 B（574 KB）**：

| 文件 | SHA-256 | 差异 |
|---|---|---|
| `apk/tvhome-balanced.apk` ⭐ | `394d3ce8f8dabdd03399c469c8e578e4ea23c8ee20c25a91e9a50465e496ec85` | 只开作者为弱 GPU 准备的两个开关 |
| `apk/tvhome-lite.apk` | `302913b7e214d33d4392b335898366cfbc67ddca9351f046e7343c3a85f2e180` | 再关动画与光晕 |

弱机配置改动（**已从编译后的 `resources.arsc` 读回验证**，不是改了源码就算）：

| 项 | 上游默认 | balanced | lite | 上游注释依据 |
|---|---|---|---|---|
| `reduced_motion` | false | **true** | **true** | 「for TVs whose GPU cannot keep up…draws far fewer frames，动画 ≤90ms，5 帧内落定」 |
| `glow_snap` | false | **true** | **true** | 「a slow GPU such as the **Mali-G52** cannot keep up with」← 本机 Mali-G31 MP2 更弱 |
| `animations` / `ambient_glow` / `clock_glow` / `cinematic_dots` | true | true | **false** | 持续 GPU 开销 |
| `wallpaper_true_color` | false | 保持 | 保持 | 「RGB_565 **4MB@1080p**；true 是 8MB, **for TVs with 2 GB or more**」← 默认值正好适合 1GB |
| `sky_intensity` | 0 | 保持 | 保持 | 天空渲染默认就关 |

实测规格：`minSdk 26` / `targetSdk 34` / **无 native-code（0 个 .so）** / **无 INTERNET 权限** / 运行时依赖只有 `androidx.recyclerview:1.3.2` + `androidx.dynamicanimation:1.0.0`。

`launcher/gen_debloat.py` 把 C1Pro Key 的 `packages.json` 转成上游格式的 `debloat.txt`（**上游 434 个机型清单里没有康佳/SAIER/YIUI**，必须自己生成），四级分类 + 投影仪专用白名单（光学/对焦/梯形校正/HDMI 信源/工厂测试等绝不禁）。写它时抓到并修掉 3 个会造成实际损害的分类 bug，见复盘文档 §7。

---

## 三、片源实测（`tvbox-research/`）

**实测了 58 条多仓线路**（来自 `yangxiaoge/tvbox_cust` 的 `多仓.json`）→ 只有 **7 条**返回合法配置，其余 404 / 401 / 超时 / SSL 失败 / 返回 HTML 或 PNG / 已停更。

覆盖最全的「俊佬 top98.json」（24 站，欧美日韩国产港台网盘全命中）—— **它的 spider jar 已经 404，24 个 type=3 站全废**。这就是依赖 jar 的下场。

**改测 16 个 CMS 采集站，3 个全通过**（HTTP 200 + 返回真实影片 + 搜索正常 + 播放地址是 m3u8）：

| 采集站 | API | 片库量 | 响应 |
|---|---|---|---|
| 暴風 | `https://bfzyapi.com/api.php/provide/vod` | **170,522** | 1.3-1.7s |
| 非凡 | `http://cj.ffzyapi.com/api.php/provide/vod` | 98,934 | **1.1s（最快）** |
| 量子 | `https://cj.lziapi.com/api.php/provide/vod` | 162,332 | 2.4-7.0s |

从 `?ac=list` 抓到的**真实分类表**（不是猜的）覆盖欧美日韩中：
`国产剧 / 欧美剧 / 韩国剧 / 日本剧 / 香港剧 / 台湾剧 / 海外剧 / 泰国剧` + `国产动漫 / 日韩动漫 / 欧美动漫 / 港台动漫 / 海外动漫` + `大陆综艺 / 港台综艺 / 日韩综艺 / 欧美综艺` + 电影全分类。

**关键设计：配置内置进 C1Pro Key，走 loopback** —— FongMi 的配置地址填 `http://127.0.0.1:8787/tvbox.json`（或极短别名 `/t`），不依赖任何外部主机、不依赖 U 盘路径、**主线路不挂 spider jar**（jar 死了照样能看）。

配置里针对弱机的优化：`ijk` 强制 `mediacodec=1` + `mediacodec-hevc=1`（走 RK3326 的 VPU 硬解，软解必掉帧）、60 个广告域名黑名单、`lives:[]`、`spider:""`。

---

## 四、最终 App 组合（4 个，约 57.5 MB）

| # | App | 大小 | 职责 | 能否省 |
|---|---|---|---|---|
| 1 | **C1Pro Key**（自研） | 119 KB | 开 ADB、侦察、精简、去广告 DNS、HDMI 探测、内置片源配置、agent 远控 | 不能，是前提 |
| 2 | **cleanyourtv launcher** | 574 KB | 桌面：替换 YIUI 首页 | 可选 |
| 3 | **FongMi/TV** | 44.7 MB | **播放器：唯一能播片的** | 不能 |
| 4 | **MiracastReceiver** | 12.6 MB | 投屏：AirPlay + DLNA + Miracast | 可省（FongMi 自带 DLNA 接收） |

**launcher 和 FongMi 不是竞品**：launcher 无 INTERNET 权限、无 video，物理上不可能播片，它只是点磁贴启动别的 App。（这个框定错误我犯过一次，见复盘文档 §8.1）

全部开源/免费，**无收费/订阅/VIP**。明确排除：乐播投屏（VIP+广告）、AirScreen（非开源 freemium）、**GKD/李跳跳（实测 v1.11.6/v1.12.1/v1.13.0-beta-7 全线只出 arm64-v8a + x86_64，32 位装不上）**、webtv/DuoTV（99MB 太重）、Kodi（200MB+）、universal-miracast-sink（需 Android 10+/root）。

---

## 五、投屏 / 镜像 / HDMI：三件事实现层完全不同

| 协议 | 谁在用 | 实现层 | 本机 |
|---|---|---|---|
| **DLNA/UPnP** | B站/优酷/爱奇艺的「TV」按钮、VLC、Windows 播放到、Emby | 纯 App 层 | ✅ 无需 root |
| **AirPlay** | iPhone/Mac 屏幕镜像 | 纯 App 层 | ✅ 无需 root |
| **Miracast/WFD** | Win+K、安卓系统「投屏」 | **系统层**，需系统广播 WFD IE | ⚠️ 待实测 |

**Google 自 Android 8.0 起在 AOSP 禁用了 Miracast**。若 `wifi_display_on=1` 说明厂商自己实现了 sink，MiracastReceiver 可直接接管不需 root；否则需要 signature 级 `CONFIGURE_WIFI_DISPLAY`（**平台签名可能拿到，已写进 Manifest 并加了探测**）；都拿不到就走 scrcpy 反向镜像（`tools-dl/scrcpy-win64-v5.0.1/`）。

**HDMI 有两种实现，必须探明**：① Android TvInputFramework（`content://android.media.tv/passthrough/<组件>/<HWn>`，各厂商组件名不同）② **硬件直通**（遥控器「信源」键直接切面板，不经过 Android，便宜投影仪常见）。C1Pro Key 的 `Recon.hdmi()` 会扫 `android.media.tv.TvInputService` + 所有名字含 tvinput/hdmi 的服务 + `dumpsys tv_input` 来判定。

上游 Wanbo T6 Max 的设备记录**反过来验证了这套设计**：「The hardware provider is `com.droidlogic.tvinput`, **not the player package**」+「**An HDMI screenshot was empty**」→ 要探的是 TvInputService 不是播放器包，且 HDMI 是硬件 overlay 截屏看不到、判断成功要靠 `resumedActivity`。

---

## 六、去广告：Android 9 内置 Private DNS

**GKD 装不上**（无 armeabi-v7a），所以去广告走 DNS 层 —— 反而更彻底：

```bash
python agent.py --host <IP> --token <tok> dns          # dns.adguard-dns.com
python agent.py --host <IP> --token <tok> dns off      # 恢复
```

等价于 `settings put global private_dns_mode hostname` + `private_dns_specifier dns.adguard-dns.com`。
**零安装、零 root、Android 9 内置**。C1Pro Key 的 `POST /tune` 已包含这一步，写完还会读回确认。

三层叠加：DNS 层（全系统）+ 播放器 `ads` 黑名单（60 个域名）+ 精简层（`disable` 预装）。

---

## 七、提升清晰度（软件无法提升面板分辨率，但 9 条真实有效）

1. **关掉数字梯形校正** ← 收益最大。数码校正 = 软件插值缩放，**直接牺牲分辨率**，边缘毛刺。C1 Pro 的"四向校正"是纯数字的
2. **查清并匹配真实输出分辨率**：`wm size` / `dumpsys display` / `dumpsys SurfaceFlinger`；不匹配就 `wm size 1280x720`
3. **缩小画面尺寸**：同像素数投 60 寸比 100 寸清晰得多（**免费的清晰度**）
4. **开机 10 分钟后重新对焦**（LED 升温焦点会漂）
5. **高码率 1080p 远好于低码率 4K**：RK3326 **无 4K 硬解**，1080p 至少 8Mbps
6. 硬解 + 不拉伸 + **关掉 MEMC/动态对比/"画质增强"**（这类机器上通常是负优化）
7. 全暗环境 + 白幕/灰幕（实际 ANSI 约 150-300，营销"12000流明"是光源流明）
8. 清洁镜头、避免起雾
9. HDMI 输入时让信号源分辨率 = 面板原生分辨率

⚠️ **网上"康佳 C1 Pro 4K / 2000 ANSI"的评测是 AI 编的假信息**（有一篇说它用"BOE 156 英寸 4K VA 面板"——那是电视面板）。硬证据：RK3326 的 VPU 规格是 **1080P H.265/H.264/VC-1/MPEG/VP8 解码，没有 4K 硬解**。

---

## 八、内存预算（1GB RAM 的现实）

系统 500-600MB + C1Pro Key ~15MB + MiracastReceiver 待机 ~30MB → **剩 ~300MB 给 FongMi 播放**。

所以：不要同时装多个常驻投屏接收端、**精简预装的收益比换任何播放器都大**、播放时关弹幕、`lives:[]`、C1Pro Key 的截屏已压缩到 1280 宽 / `maxImages=1`。

---

## 九、构建

### C1Pro Key（纯离线，不用 Gradle）

```powershell
powershell -ExecutionPolicy Bypass -File c1prokey\build.ps1
powershell -ExecutionPolicy Bypass -File c1prokey\tests\run_all.ps1   # 94 项自测
```

流水线：`aapt2 compile` → `aapt2 link`（生成 R.java）→ `javac`（`-source 8 -target 8 -bootclasspath android-28.jar`）→ `jar` → `java -cp lib/d8.jar com.android.tools.r8.D8 --min-api 26` → .NET ZipArchive 塞 `classes.dex` → `zipalign` → `java -jar lib/apksigner.jar sign`（v1+v2+v3）签两个变体。

### launcher（Gradle）

```powershell
powershell -ExecutionPolicy Bypass -File launcher\build-launcher.ps1 -Variant balanced
powershell -ExecutionPolicy Bypass -File launcher\build-launcher.ps1 -Variant lite
powershell -ExecutionPolicy Bypass -File launcher\build-launcher.ps1 -Variant stock   # 完全不改上游默认值
```

需要 JDK 17 + platform 34 + build-tools 34.0.0 + Gradle 8.9 + AGP 8.5.2。

**构建踩的坑全部记录在 [`docs/00-全过程复盘-顺畅事项与坑.md`](docs/00-全过程复盘-顺畅事项与坑.md) §4-§5**，其中最容易反复踩的两条：
- `.ps1` 含中文**必须带 UTF-8 BOM**，而 `.gradle` **必须无 BOM** —— 两个方向相反
- 备份文件**绝不能放在 `res/` 树里**，aapt2 会因非 `.xml` 后缀直接失败

---

## 十、待实测（设备不在手边，全部由 APK 上机后回答）

- 平台证书是否 == AOSP platform testkey（`c8a2e9bc…2ab8`）→ 决定 signature 权限路线
- OTA 证书是否 == AOSP testkey（`a40da80a…f5dc`）→ 决定"自制 OTA 不拆机刷 /system"路线
- SELinux permissive / enforcing · 有没有 `su` · `ro.debuggable`
- 5555 / 3268 / **3333** / 5556 是否已在听（Wanbo T6 Max 实测广播在 3333，HY300 系用 3268 —— **厂商改端口很常见**）
- `com.android.settings/.DevelopmentSettings*` 是否还存在 · 有没有 TvInputService
- 真实 RAM 与面板分辨率
- `wifi_display_on` 是否为 1（决定 Miracast 要不要 root）
- YIUI 的 HOME 守卫属于哪一类（上游两台 Android 9 投影仪都踩到：`set-home-activity` 打印 Success 但 HOME 仍指原厂桌面）
- **U 盘能不能装 APK**（🔴 P0：不行的话第一步就断，兜底很弱）

---

## 参考

- [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv)（51,586 stars）· [docs/launcher.md](https://github.com/Gathin23/cleanyourtv/blob/main/docs/launcher.md) · [docs/devices/](https://github.com/Gathin23/cleanyourtv/tree/main/docs/devices)（131 份设备记录）
- [FongMi/TV](https://github.com/FongMi/TV)（GPL-3.0，10,300 stars）· [FongMi/Release](https://github.com/FongMi/Release/releases)
- [weekdayjast/MiracastReceiver](https://github.com/weekdayjast/MiracastReceiver)（MIT）· [addozhang/leancast](https://github.com/addozhang/leancast)（Apache-2.0）· [jqssun/android-airplay-server](https://github.com/jqssun/android-airplay-server)（GPL-3.0，F-Droid 上架）
- [Genymobile/scrcpy](https://github.com/Genymobile/scrcpy)（Apache-2.0，153,972 stars）· [scrcpy DEVELOP.md](https://github.com/Genymobile/scrcpy/blob/master/DEVELOP.md)（为什么普通 App 做不到：截屏权限授予给 `shell`，输入注入用 hidden `InputManager.injectInputEvent`）
- [qist/tvbox](https://github.com/qist/tvbox)（12,590 stars）· [yangxiaoge/tvbox_cust](https://github.com/yangxiaoge/tvbox_cust) · [Effangyi/tvapp](https://github.com/Effangyi/tvapp)
- [gkd-kit/gkd](https://github.com/gkd-kit/gkd)（GPL-3.0，43,970 stars，**但无 armeabi-v7a**）
- [XDA：PX30/RK3326 规格](https://xdaforums.com/t/px30-rk3326-successor-of-px5.3871416)（1080P 解码，无 4K 硬解）· [充电头网 RK3326-S 实测](https://chongdiantou.com/archives/1780059166729.html)
- [投影时代：全面了解投影梯形校正，切不可滥用](http://m.pjtime.com/2019/1/m322638527288.shtml)（数码梯形校正牺牲分辨率的原理）
- [Home Assistant 社区：Android TV HDMI passthrough intent](https://community.home-assistant.io/t/android-tv-hdmi/234411/98)（各厂商 TvInputService 组件名实例）
- [FoxLost/universal-miracast-sink](https://github.com/FoxLost/universal-miracast-sink)（Miracast sink 需要 Android 10+/root/平台签名的技术细节）

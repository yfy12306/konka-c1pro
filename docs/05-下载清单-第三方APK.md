# 第三方 APK 下载清单（压缩包内不含本体，请在联网电脑上下载）

> 生成时间：2026-11-04
> 下面每个 APK 我都已经**实际下载并用 aapt2 验证过规格**（包名 / minSdk / native ABI / 大小 / SHA-256），
> 不是照抄网页参数。下载后请用 SHA-256 核对，确认拿到的是同一个文件。
>
> **本机是 32 位 ARM（armeabi-v7a）+ Android 9（API 28）**，下载时务必选对 ABI，
> 选错（arm64-v8a）会装不上或跑不起来。

---

## 一、必装（2 个）

### 1. FongMi/TV —— 点播播放器本体 ⭐

**这个是干啥的**：TVBox 系的开源分支（也叫「OK影视」「蜂蜜影视」）。它本身**不含任何影片内容**，
只是一个"壳"：你在里面填一个**配置地址**，它按配置去各个采集站抓影片列表、搜索、播放。
所以「壳」和「源」是分离的 —— 壳装一次就行，源随时可换。

它同时解决三件事：
1. **点播播放**（主力用途）：分类浏览、搜索、播放记录、收藏、字幕、倍速、片头片尾跳过
2. **DLNA 接收**：手机 B站/优酷/爱奇艺 点「TV」按钮可以投给它（官方 README 明写「互通：DLNA 投放／接收」）
3. **网页遥控**：手机浏览器打开它的本地 HTTP 端口就能当遥控器，不用装 App（5.7.1 新增「網頁遙控」）

| 项 | 值 |
|---|---|
| 版本 | **5.8.7**（versionCode 587，2026-11-01 发布） |
| 包名 | `com.fongmi.android.tv` |
| 要下的文件 | **`leanback-armeabi_v7a.apk`** ← 必须是这个（leanback=电视界面，armeabi-v7a=32位） |
| 大小 | 44,768,123 字节（42.7 MB） |
| SHA-256 | `f633039fc94bac9897c5933c61a18aabfde3c1e95ab16b26796c84b9a35439d9` |
| 实测规格 | minSdk **24**（Android 7.0）✔ / targetSdk 37 / native-code **armeabi-v7a** ✔ / 中文标签「影视」 |
| 官方下载 | `https://github.com/FongMi/Release/releases/download/5.8.7/leanback-armeabi_v7a.apk` |
| 发布页 | https://github.com/FongMi/Release/releases |
| 项目页 | https://github.com/FongMi/TV |

**不要下错的文件**：`mobile-*`（手机版，触屏界面，投影仪遥控器不好用）、`arm64_v8a`（64位，本机装不上）。

---

### 2. MiracastReceiver —— 投屏接收三合一

**这个是干啥的**：让投影仪**接收**别人投过来的画面。一个 App 同时支持三种协议：

| 协议 | 谁在投 | 状态 |
|---|---|---|
| **AirPlay** | iPhone / iPad / Mac 的「屏幕镜像」 | 作者标注「✅ 完美支持」 |
| **DLNA/UPnP** | B站 / 优酷 / 爱奇艺 / Emby / Plex / VLC / Windows「播放到」 | 作者标注「✅ 完美支持」 |
| **Miracast/WFD** | Windows `Win+K`、安卓系统自带「投屏」整屏镜像 | 「✅ 支持（部分需 root）」，见下方说明 |

作者做它的原因（README 原话）：「由于电视投屏广告日益猖獗，**乐播投屏只允许本人快乐几分钟**，
本人深感震惊、愤怒、无奈…做出了一个违背祖宗的决定：自己开发一个投屏 APK。
拒绝广告绑架，拒绝几分钟体验卡。」

| 项 | 值 |
|---|---|
| 版本 | **v1.2.11**（versionCode 16，**2026-11-03 发布**，很新） |
| 包名 | `com.weekd.miracastreceiver` |
| 要下的文件 | **`miracast-receiver-v1.2.11-armeabi-v7a.apk`** |
| 大小 | 12,641,711 字节（12.1 MB） |
| SHA-256 | `e7b9aea09d1f03c23802c7bb13fe8f318049798bafda283954d74894e8a57460` |
| 实测规格 | minSdk **21**（Android 5.0）✔ / targetSdk 36 / native-code **armeabi-v7a** ✔ / Kotlin + Leanback + ExoPlayer(Media3) |
| License | **MIT** |
| 官方下载 | `https://github.com/weekdayjast/MiracastReceiver/releases/download/v1.2.11/miracast-receiver-v1.2.11-armeabi-v7a.apk` |
| 发布页 | https://github.com/weekdayjast/MiracastReceiver/releases |
| 项目页 | https://github.com/weekdayjast/MiracastReceiver |

**关于 Miracast 的重要说明**：Google 自 Android 8.0 起在 AOSP 里禁用了 Miracast。所以：
- 若本机 `wifi_display_on = 1`（厂商自己实现了 sink）→ **不需要 root**，MiracastReceiver 直接接管会话
- 若为 0 → 广播 WFD IE 需要 signature 级 `CONFIGURE_WIFI_DISPLAY` 权限，普通 App 拿不到；
  但 **C1Pro Key 用平台 testkey 签名时可能拿到**（我已把这个权限写进 Manifest 并加了探测）
- 都拿不到 → 整屏镜像改用 **scrcpy**（电脑侧反向镜像+控制），或走 DLNA/AirPlay

**装完先跑这条命令确认属于哪种情况**：
```bash
python agent.py --host <投影仪IP> --token <tok> exec "settings get global wifi_display_on"
```
或直接看投影仪屏幕的「投屏能力」板块（第 20 个），结论行会直接告诉你。

其它特性：开机自启（`BootReceiver`，除 `BOOT_COMPLETED` 外还监听国产盒子常用的 `QUICKBOOT_POWERON` 和升级后的 `MY_PACKAGE_REPLACED`）；端到端延迟 60-130ms；支持手动旋转画面。

---

## 二、备用（1 个，可选）

### 3. LeanCast —— 极简 DLNA 接收

**这个是干啥的**：只做 DLNA/UPnP 接收这一件事，不支持 AirPlay 和 Miracast。
存在的意义是**极轻**：纯 Kotlin、**无 native 库**、5.4 MB，作者称「比原生 TV launcher 还轻」，
零分析、零非局域网网络请求。**1GB 内存吃紧时用它替代 MiracastReceiver。**

关键：**它在 Fire OS 7 / Android 9 / 32 位 MTK SoC 上实测通过** —— 设备画像和这台几乎一样。

| 项 | 值 |
|---|---|
| 版本 | **v0.2.7**（versionCode 10，2026-10-31 发布） |
| 包名 | `io.leancast` |
| 要下的文件 | `LeanCast-0.2.7.apk`（单 APK 覆盖全部 ABI，因为没有 native 库） |
| 大小 | 5,421,795 字节（5.2 MB） |
| SHA-256 | `e784f3599683fff09812667f88f87be0f4e45fd363c61d90a4ec9b5658af51d1` |
| 实测规格 | minSdk **21** ✔ / targetSdk **28**（正好等于本机 API）/ **无 native-code** ✔ |
| License | **Apache-2.0** |
| 官方下载 | `https://github.com/addozhang/leancast/releases/download/v0.2.7/LeanCast-0.2.7.apk` |
| 项目页 | https://github.com/addozhang/leancast |

启动命令（作者给的）：`adb shell am start -n io.leancast/io.leancast.app.MainActivity`
启动一次即开始接收服务，之后出现在所有 DLNA 发送端的设备列表里；可在 App 内改设备名、开开机自启。

---

## 三、可选（1 个，一般不需要）

### 4. AirPlay Server —— 专门的 AirPlay 2 接收端

只有当 MiracastReceiver 的 AirPlay 在你手机上不好用时才需要它。**27 MB 偏重，1GB 内存上不建议常驻。**

| 项 | 值 |
|---|---|
| 版本 | v0.0.36（versionCode 36，2026-10-19） |
| 包名 | `io.github.jqssun.airplay` |
| 文件 | `app-release.apk` |
| 大小 | 27,335,496 字节（26.1 MB） |
| SHA-256 | `b8c7c595ed93f91562feedce92c27800f08f9c84df424f6ac2045e82324cf2a4` |
| 实测规格 | minSdk **23** ✔ / native-code 含 **armeabi-v7a** ✔ / GPL-3.0 / **F-Droid 已上架**（`io.github.jqssun.airplay`） |
| 官方下载 | `https://github.com/jqssun/android-airplay-server/releases/download/v0.0.36/app-release.apk` |

特性：第一个开源 AirPlay 2 接收端；屏幕镜像 H.264/H.265；音频 AAC-ELD/AAC-LC/ALAC；
支持 Android TV 的 **D-pad 导航**（投影仪遥控器可用）；可选 PIN 认证；画中画；调试浮层显示 FPS/码率/编解码器。
限制：不支持 DRM 内容（如 Apple TV App 的受保护影片）。

---

## 四、明确不要下载的

| 应用 | 原因 |
|---|---|
| **GKD（李跳跳）** | ⚠️ **本机装不上**。我下了 v1.11.6 / v1.12.1 / v1.13.0-beta-7 三个版本用 aapt2 验证，**全线只出 `arm64-v8a` + `x86_64`，没有 armeabi-v7a** → 32 位 RK3326 无法安装。去广告改走 Android 9 内置的 Private DNS（`agent.py dns`，零安装零 root） |
| **乐播投屏** | 商业软件，广告 + VIP 订阅 + "几分钟体验卡" |
| **AirScreen** | 非开源，freemium 带广告；且官方说明 Miracast 自 Android 8.0 已被 Google 禁用 |
| **webtv / DuoTV** | GPL-3.0 且功能更强，但 `leanback-armeabi_v7a` **99 MB**（FongMi 官方版 44.7 MB）→ 1GB 内存风险太高 |
| **Kodi** | 开源但 200MB+，1GB 内存上很吃力 |
| **universal-miracast-sink** | 需要 Android 10+ / root / Magisk / 平台签名，本机 Android 9 不满足 |
| **各种"破解版/去广告版"APK** | 来路不明的重打包 APK 是恶意软件主要载体。本方案不需要它们 |

---

## 五、下载方式与踩坑记录（重要）

### 推荐：直接用官方 GitHub URL

我实测过（2026-11-04，中国大陆网络）：

| 方式 | 结果 |
|---|---|
| **官方直连** `github.com/.../releases/download/...` | ✅ **可用**，但慢（FongMi 44.7MB 用了 118 秒）。**推荐** |
| `gh-proxy.net` 镜像 | ❌ **不能直下**：返回 556 字节的 JS 跳转页面（反爬），不是 APK。用**浏览器**打开可以（浏览器会执行跳转），用脚本/命令行不行 |
| `gh-proxy.com` / `github.moeyy.xyz` / `ghfast.top` | ❌ 从本机 SSL 握手超时 |
| `api.github.com` | ✅ 可用（拿 release 元数据和 `browser_download_url`） |

**结论**：
- **用浏览器下载** → 官方 URL 或 `gh-proxy.net` 镜像都行（浏览器能跟随 JS 跳转，镜像更快）
- **用脚本下载** → 只能用官方 URL（慢但可靠）

### 一键下载脚本

压缩包内附了两个等价脚本，在联网的电脑上跑任意一个：

```powershell
# Windows PowerShell（自带，无需安装任何东西）
powershell -ExecutionPolicy Bypass -File 下载第三方APK.ps1
```

```bash
# 或 Python 3（跨平台，只用标准库）
python 下载第三方APK.py
```

两个脚本都会：下载到 `apps/` 目录 → **逐个校验 SHA-256** → 用 aapt2 验证 ABI（如果本机有 Android SDK）→ 打印结果表。
校验不通过会明确报错并删除坏文件，不会让你把损坏的 APK 拷到 U 盘。

### 手动下载后的校验

```powershell
Get-FileHash .\leanback-armeabi_v7a.apk -Algorithm SHA256
# 应为 f633039fc94bac9897c5933c61a18aabfde3c1e95ab16b26796c84b9a35439d9
```

```bash
sha256sum leanback-armeabi_v7a.apk
```

---

## 六、内置配置信息（不需要下载，C1Pro Key 自带）

**片源配置不在压缩包里，也不需要你下载** —— 它已经**内置在 C1Pro Key 里**，通过本机 loopback 提供。

### 配置版本

| 项 | 值 |
|---|---|
| 配置版本 | **`c1pro-1.0-20261104`** |
| 适配播放器 | FongMi/TV 5.8.7（也兼容 TVBox 系其它壳：影视仓、takagen99/Box 等） |
| 生成时间 | 2026-11-04 |
| 采集站实测时间 | 2026-11-04（HTTP 200 + 返回真实影片 + 搜索正常 + 播放地址是 m3u8，四项全过） |

### 配置地址（填进 FongMi 的唯一一步）

```
FongMi → 设置 → 配置地址 → 填：

    http://127.0.0.1:8787/tvbox.json

（端口以投影仪屏幕顶部大字显示的为准；8787 被占时 C1Pro Key 会自动往后试 10 个端口）
```

**为什么走 127.0.0.1 而不是外部 URL**：
- 不依赖任何外部主机 —— 某个大佬删库/换域名/接口失效都不影响
- 不依赖 U 盘路径 —— 不用管 U 盘插在哪、叫什么盘符
- **主线路不挂 spider jar** —— jar 一 404 整个配置的 type=3 站点全废
  （实测「俊佬 top98.json」的 jar 已 404，它 24 个站全死）

### `/tvbox.json` 返回的多仓线路（6 条，可在 FongMi 里切换）

| # | 线路名 | 站点数 | 覆盖 | 是否依赖 jar |
|---|---|---|---|---|
| ① | **C1Pro定制·采集站(无jar·最稳)** | 8（3主+5备） | 欧美/日韩/国产/港台/动漫/综艺 | **否** ⭐ |
| ② | 香雅情 | 55 | **欧美/日韩/动漫/国产/港台/网盘全命中** | 是（实测 jar 可达） |
| ③ | 挺好分享 | 46 | 日韩/动漫/网盘（秒播多线） | 是（实测 jar 可达，172ms） |
| ④ | 科技长青 | 72 | 日韩/动漫/网盘（4K） | 是 |
| ⑤ | 动漫城 | 27 | 动漫专精 | 是（jihulab，实测可达） |
| ⑥ | 王二小 | 98 | 日韩/动漫/国产/网盘 | 是 |

外部线路（②-⑥）全挂了也照样能看，走①；①挂了还能切②-⑥。

### 主线路①的采集站（实测数据）

| 采集站 | API | 片库量 | 响应 | 搜索 |
|---|---|---|---|---|
| **暴風** | `https://bfzyapi.com/api.php/provide/vod` | **170,522** | 1.3-1.7s | ✔ |
| **非凡** | `http://cj.ffzyapi.com/api.php/provide/vod` | 98,934 | **1.1s（最快）** | ✔ |
| **量子** | `https://cj.lziapi.com/api.php/provide/vod` | 162,332 | 2.4-7.0s | ✔ |
| 海外看（备用） | `https://haiwaikan.com/api.php/provide/vod` | — | 本机网络不通 | — |
| 索尼（备用） | `https://suoniapi.com/api.php/provide/vod` | — | 本机网络不通 | — |
| 光速（备用） | `https://api.guangsuapi.com/api.php/provide/vod` | — | 本机网络不通 | — |
| 紅牛（备用） | `https://www.hongniuzy2.com/api.php/provide/vod` | — | 本机网络不通 | — |
| 天空（备用） | `https://api.tiankongapi.com/api.php/provide/vod` | — | 本机网络不通 | — |

备用站在本机当前网络不通（连接重置/超时/DNS失败），但**换个网络或运营商常常就通了**，
失效时 FongMi 会自动跳过，不影响使用。

### 分类表（从 `?ac=list` 抓的真实数据，不是猜的）

```
电影：电影片 / 动作片 / 喜剧片 / 恐怖片 / 科幻片 / 爱情片 / 剧情片 / 战争片 / 纪录片
剧集：国产剧 / 欧美剧 / 韩国剧 / 日本剧 / 香港剧 / 台湾剧 / 海外剧 / 泰国剧
动漫：国产动漫 / 日韩动漫 / 欧美动漫 / 港台动漫 / 海外动漫 / 动画片
综艺：大陆综艺 / 港台综艺 / 日韩综艺 / 欧美综艺
其它：体育赛事 / 足球 / 篮球 / 短剧
```

**你要的欧美日韩中全覆盖。** 已剔除的垃圾分类：理论片、伦理片、福利、AI漫剧、电影解说、预告片、斯诺克、短剧子类刷屏。

### 配置里针对这台弱机做的优化

| 项 | 值 | 为什么 |
|---|---|---|
| `ijk` 硬解 | **`mediacodec=1` + `mediacodec-hevc=1`** | 走 RK3326 的 VPU 硬解 1080p H.264/H.265。**软解在 4×A35@1.3GHz 上必然掉帧，这两项是"卡不卡"的关键** |
| `ads` | **60 个广告域名黑名单** | cnzz 全家、baidu hm、googletagmanager、ffzyad 等，播放前的贴片广告请求直接掐掉 |
| `lives` | `[]`（空） | 你不看直播，不加载直播模块省内存 |
| `spider` | `""`（空） | 明确不挂 jar，避免 jar 失效导致全废 |
| `parses` | 只留 2 条兜底 | 采集站直出 m3u8，正常用不到解析接口 |

### 取配置内容的命令（想自己改的话）

```bash
python agent.py --host <投影仪IP> --token <tok> tvbox            # 看多仓配置
python agent.py --host <IP> --token <tok> tvbox --cms            # 只看主线路
python agent.py --host <IP> --token <tok> tvbox -o my.json       # 存到文件自己改
```

压缩包里的 `config/c1pro.json` 和 `config/c1pro-min.json` 是同一份配置的离线副本，
方便你在没有投影仪在手边时查看/编辑。**改完可以放到任意 HTTP 服务器上，把地址填进 FongMi 即可**
（不一定要走 C1Pro Key 的 loopback）。

---

## 七、下载完的安装顺序

1. U 盘拷 3 个 APK：`C1ProKey-platform.apk`（压缩包内已有）、`leanback-armeabi_v7a.apk`、`miracast-receiver-v1.2.11-armeabi-v7a.apk`
2. 投影仪上逐个安装（自带文件管理器）
3. **打开一次 C1Pro Key**，等 1-3 分钟自动跑完，记下屏幕顶部的 `IP:端口` 和 `token`
4. 打开 FongMi（图标名「影视」）→ 设置 → 配置地址 → 填 `http://127.0.0.1:8787/tvbox.json` → 确定
5. 首页出现「暴風/非凡/量子」等源 → 进「欧美剧」/「韩国剧」/「日本剧」/「国产剧」分类，或直接搜索片名
6. 打开一次 Miracast Receiver（启动接收服务，可开开机自启）
7. 电脑侧（可选）：`python agent.py auto` 一键精简+去广告+开ADB，然后 `adb connect <IP>:5555 && scrcpy`

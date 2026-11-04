# cleanyourtv launcher —— 已为康佳 C1 Pro 编译好

> 上游：https://github.com/Gathin23/cleanyourtv （`launcher/` 目录，versionCode 12 / versionName 3.3）
> 编译时间：2026-11-04 · 编译环境：JDK 17.0.13 + Gradle 8.9 + AGP 8.5.2 + compileSdk 34 + build-tools 34.0.0
> **这是桌面（Home），不是播放器。它不能播片，看片仍然需要 FongMi。**

---

## 1. 它是什么、不是什么

| 是 | 不是 |
|---|---|
| Android TV 的**桌面/首页**（回答 HOME 键的那个 App） | ✘ 不是操作系统 / ROM |
| Apple TV 风格的磁贴界面：时钟、日期、问候语、壁纸、App 磁贴 | ✘ **不能播放任何视频** |
| Inputs 菜单（通过 TvInputManager 切 HDMI 信源） | ✘ **没有 INTERNET 权限**，连下载封面都做不到 |
| 遥控器按键重映射、时钟屏保、Module cards | ✘ 不含任何影片内容或片源 |
| 点磁贴 → **启动对应的 App** | ✘ 不替换内核、不动 vendor、不刷机 |

上游文档原话：

> "A small native home screen for Android TV: **about 572 KB**, plain Java, **built for TVs with 1 GB of RAM**. **No blur, no video, no network permission, no background services.**"

**它和 FongMi 的关系**：
```
launcher（桌面）  →  点磁贴  →  FongMi（播放器）  →  按配置去采集站抓片并播放
                                                        ↑
                                              配置来自 C1Pro Key 的 loopback
```

---

## 2. 两个变体，先装 balanced

| 文件 | 大小 | SHA-256 | 配置 |
|---|---|---|---|
| **`tvhome-balanced.apk`** ⭐ | 588,129 B | `394d3ce8f8dabdd03399c469c8e578e4ea23c8ee20c25a91e9a50465e496ec85` | 只开作者为弱 GPU 准备的两个开关，外观基本不变 |
| `tvhome-lite.apk` | 588,129 B | `302913b7e214d33d4392b335898366cfbc67ddca9351f046e7343c3a85f2e180` | 再关掉动画和光晕，最流畅但视觉最朴素 |

**先装 balanced**，用遥控器翻几页看顺不顺；如果掉帧明显，再换 lite。
（两个 APK 包名相同 `com.gathin.tvhome`、签名相同，**可以直接覆盖安装**，不用先卸载。）

### 实际改动的配置项（已从编译后的 resources.arsc 里读回验证）

| 配置项 | 上游默认 | balanced | lite | 上游注释原文（为什么这么改） |
|---|---|---|---|---|
| `reduced_motion` | false | **true** | **true** | 「**for TVs whose GPU cannot keep up**（MediaTek MT5895 on Android 10 is the known case）. true keeps the GPU drawing path but calms the movement and **draws far fewer frames**: the highlight slides with no bounce and settles within 5 frames, every animation lasts 90 ms or less」 |
| `glow_snap` | false | **true** | **true** | 「which a slow GPU such as the **Mali-G52** cannot keep up with」← 本机是 **Mali-G31 MP2，比 G52 更弱** |
| `animations` | true | true | **false** | 机内设置里也能开关（长按 Settings 磁贴 → Launcher settings → Animations） |
| `ambient_glow` | true | true | **false** | 环境光晕是持续 GPU 开销 |
| `clock_glow` | true | true | **false** | 时钟光晕 |
| `cinematic_dots` | true | true | **false** | 装饰性粒子 |
| `wallpaper_true_color` | false | false（保持） | false（保持） | 「Wallpapers decode as RGB_565 (2 bytes a pixel, **4 MB at 1080p**)… true decodes them in 32-bit colour: **8 MB, for TVs with 2 GB or more**」← 默认值正好是 1GB 机器该用的 |
| `sky_intensity` | 0 | 0（保持） | 0（保持） | 天空渲染，默认就是关的 |
| `show_stats` | false | false（保持） | false（保持） | 时钟下那行 CPU/内存/存储，调试时可临时开 |
| 网格硬件层 | 关 | 关（保持） | 关（保持） | 「about **6 MB of graphics memory at 1080p**, so it is **off by default**」 |

**上游默认值本来就偏向弱机**，我只加了两个作者专门为"GPU 跟不上"准备的开关。

---

## 3. 实测规格（aapt2 验证，不是抄网页）

```
package: name='com.gathin.tvhome' versionCode='12' versionName='3.3'
         compileSdkVersion='34'
sdkVersion:'26'          ← minSdk 26 = Android 8.0，本机 Android 9 ✔
targetSdkVersion:'34'
application-label:'Home'
（无 native-code 行）      ← 确认无 native 库
（无 INTERNET 权限）       ← 确认无网络权限
```

权限只有 5 个：
```
ACCESS_NETWORK_STATE      读网络连接状态（判断有没有网，不联网）
ACCESS_WIFI_STATE         读 Wi-Fi 状态（网络药丸显示 SSID）
ACCESS_FINE_LOCATION      Android 9 上扫 Wi-Fi 列表需要（安装脚本会 pm grant）
WRITE_SECURE_SETTINGS     signature|privileged，普通侧载拿不到；用于 restore_key_services
yandex.tv.permission.ACCESS_TV_SOURCE   第三方 TV 信源权限（Yandex TV 用，本机无效但无害）
```

APK 内部构成（72 个条目）：
```
classes.dex        474,208 → 233,566 B   全部代码
resources.arsc     235,532 B（stored）    109 个配置项 + 31 种语言的字符串
res/fK.ttf         110,884 →  56,074 B   Outfit 字体（OFL 许可）
AndroidManifest.xml 13,992 →   3,162 B
其余 68 个条目      都是小图标/布局/壁纸缩略图
.so 文件            0 个  ← 纯 Java
```

**对比**：FongMi 44.7 MB（含 ExoPlayer/mpv/FFmpeg + Python/Node.js/QuickJS/Thunder/tvbus 五种运行时），launcher 574 KB。

---

## 4. 为什么判断"带得动"

1. **上游明写为 1GB RAM 的 TV 设计**（见 §1 引文）
2. **只有 2 个运行时依赖**：`androidx.recyclerview:1.3.2` + `androidx.dynamicanimation:1.0.0`。无 Kotlin 运行时、无 native、无图片加载库、无 DI 框架
3. **R8 全量优化**：`minifyEnabled true` + `shrinkResources true`，build.gradle 注释写着「smaller APK, **faster start on a slow TV CPU**」
4. **无网络权限 + 无后台服务** → 不会有网络等待和常驻开销
5. **两台 Android 9 投影仪有实测记录**（上游 `docs/devices/`，131 份设备文档）：
   - **Wanbo T6 Max（Android 9 / SDK 28）**：「Its release APK, with **minSdk 26 and targetSdk 34, installed successfully using `pm install -r`**」
   - **Redmi Projector Lite（Hi3751V350，CVTE ROM，Android 9 / 28）**：装上了并运行，且「**ToF ranging, autofocus and keystone correction still worked after the session**」← 换桌面**没有破坏自动对焦和梯形校正**
6. **可以量化验证，不用猜**：上游自带 `tools/bench.py`，测按键响应帧、动画结束、**jank 率**（`dumpsys gfxinfo <pkg> framestats`）、冷启动（`am start -W`）、**整机 idle CPU**、**launcher 自己的 PSS 内存**，而且「Nothing on the TV is changed」纯只读：
   ```bash
   TV_HOST=<投影仪IP> python tools/bench.py --keys 36 --series 3
   ```

---

## 5. 安装（需要 ADB，所以要先用 C1Pro Key 打开）

### 方式 A：用 C1Pro Key 远程装（推荐，不用电脑装 Python 依赖）

```bash
H="--host <投影仪IP> --token <tok>"
python agent.py $H upload tvhome-balanced.apk
python agent.py $H install tvhome-balanced.apk
python agent.py $H installresults          # 轮询真实安装结果
```

### 方式 B：U 盘装

拷到 U 盘 → 投影仪文件管理器 → 点击安装。

### 设为默认桌面（关键，且有坑）

```bash
# 1) 先看当前 HOME 是谁（记下这个包名，回滚要用）
python agent.py $H exec "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME"

# 2) AOT 编译，慢 CPU 上启动更快（上游安装脚本也做这步）
python agent.py $H exec "cmd package compile -m speed -f com.gathin.tvhome"

# 3) 设为 HOME（Android 9 只接受组件名，不接受裸包名）
python agent.py $H exec "cmd package set-home-activity --user 0 com.gathin.tvhome/.MainActivity"

# 4) 启动验证
python agent.py $H exec "am start -W -a android.intent.action.MAIN -c android.intent.category.HOME -n com.gathin.tvhome/.MainActivity"
python agent.py $H state        # 看 resumedActivity 是不是 com.gathin.tvhome
```

### ⚠️ 国产固件的 HOME 守卫（两份投影仪记录都踩到）

`set-home-activity` **会打印 Success，但 HOME 仍然指向原厂桌面**。两条已验证的出路：

**出路 1（可逆，优先试）**：保持原厂桌面 enabled，用 launcher 自带的 `HomeKeyService`（一个无障碍服务）做窗口重定向。Wanbo T6 Max 实测有效：
```xml
<bool name="key_filter">false</bool>
<string name="stock_home_redirect">com.yiui.home</string>   ← 换成第 1 步查到的真实包名
```
然后启用它的无障碍服务 —— **C1Pro Key 有 `WRITE_SECURE_SETTINGS` 就能程序化开启**（`POST /a11y/enable`），不用人去设置里翻。

**出路 2（Redmi Projector Lite 实测）**：禁用原厂桌面后 HOME 才落到新桌面，且重启后保持：
```bash
python agent.py $H disable <原厂桌面包名>
```
⚠️ 走这条路前**必须先确认能重启回新桌面**，否则只能靠 ADB 救。上游 `build-and-install.ps1` 里有 `Undo-Handover` 回滚逻辑，`tools/restore.sh` 也能还原。

**注意**：改 `applicationId` 成 `com.ts.launcher`（小米那套把戏）**对 CVTE 固件无效** —— 上游原话「the guard here is CVTE's, not Xiaomi's」。YIUI 可能有自己的守卫，需要实测。

---

## 6. 精简清单生成器 `gen_debloat.py`

上游有 **434 个机型清单，但没有康佳 / SAIER / YIUI / C1 Pro**（投影仪相关的 33 个是 magcubic-hy300-pro/plus、wanbo-t2/t6/t6r、xgimi×7、formovie×3、xiaomi×2、coocaa-p9、byintek×2、anker-nebula×3、epson-ls800、gadnic、alwtniet、aipro2k/4k、chiq、redmi-projector-lite），所以必须自己生成。

```bash
# 1) 从投影仪取包列表
python agent.py --host <IP> --token <tok> packages_json > packages.json
# 2) 生成 cleanyourtv 格式的清单
python gen_debloat.py packages.json -o konka-c1pro-rk3326 --stock-launcher <原厂桌面包名>
```

产出 `debloat.txt` + `tv.json` + `config.json`，格式严格照上游 `examples/magcubic-hy300-pro/`（同为 RK 系投影仪）。

**四级分类，安全优先**：

| 类 | 处理 | 说明 |
|---|---|---|
| **A 类** | 直接列出（可禁） | 手工核对过的 AOSP 通用无用包：计算器、系统音乐、彩蛋、htmlviewer、打印后台、网页屏保、壁纸备份…**只有设备上真存在才写** |
| **B 类** | **默认注释掉** | 按特征匹配的疑似广告/推荐/推送/商店/统计/语音助手/预装内容应用。每次只取消注释一个，重启验证 |
| **C 类** | **默认注释掉** | 厂商包（yiui/konka/saier/rockchip…）和未分类包，**必须人工判断** —— 这些包里往往就有设置页、桌面、对焦/梯形校正服务 |
| **D 类** | 永不禁 | 白名单，列出保留原因 |

**白名单保护的关键项**（禁了会出事）：
- 投影仪**光学/对焦/梯形校正/传感器**（keystone / autofocus / lens / lamp / tof / gyro / calibrat / geometry）→ 禁了画面会歪、糊、无法对焦
- **HDMI/信源输入服务**（tvinput / hdmi / droidlogic / passthrough）→ 禁了 HDMI 没画面
- **设置应用** → 禁了调不了机器
- **原厂桌面** → 保持 enabled，靠 set-home-activity 或 HomeKeyService 接管
- 输入法、Wi-Fi/蓝牙、系统媒体框架/编解码/DRM、电源/温控/风扇、固件更新/恢复、工厂/工程测试（**工厂菜单是 ADB 的后路之一**）、USB/存储/文件管理、遥控器/红外/CEC、无障碍（HomeKeyService 依赖）、**C1Pro Key 自身**

**我们自己要装的应用完全排除在清单外**（`com.c1pro.key` / `com.gathin.tvhome` / `com.fongmi.android.tv` / `com.weekd.miracastreceiver` / `io.leancast`），连 D 类都不列，避免误操作。

`debloat-样例(测试数据)/` 是用一份模拟 YIUI 包列表跑出来的样例，可以先看格式和分类效果。

### 写这个生成器时实测抓到并修掉的 3 个分类 bug

都是会造成实际损害的：

1. **裸子串 `play` 误保护** —— PROTECT 里 `(...|gms|gsf|play)` 的 `play` 是子串，**`mediaplayer` 和 `display` 都含 `play`**，导致 `com.cloudtv.mediaplayer`、`com.sohu.sohuvideo` 这类**最该禁的预装视频应用被当成"Google 服务框架"保护起来**。改成 `playstore|play\.store|google\.play|gmscore`
2. **广告模式漏匹配** —— `advertis` 后要求 `(\.|$)`，而 `com.yiui.advertise` 多个 `e` 就不匹配，**明显的广告包没进 B 类**。改成显式词表 + `\w*` 后缀
3. **一批短词子串误匹配** —— `ime` 命中 `time`/`runtime`/`timer`；`cast` 命中 `broadcast`/`podcast`；`led` 命中 `enabled`；`light` 命中 `highlight`；`motor` 命中 `motorola`；`color` 命中 `coloros`；`auth` 命中 `authority`；`fan` 命中 `fantasy`。全部改成段锚定 `(\.|^)xxx(\.|$)`

白名单误判的方向是"漏掉该禁的"（不会弄坏设备），但会让清单失去价值，所以必须修。

---

## 7. 重新编译

```powershell
powershell -ExecutionPolicy Bypass -File build-launcher.ps1 -Variant balanced
powershell -ExecutionPolicy Bypass -File build-launcher.ps1 -Variant lite
powershell -ExecutionPolicy Bypass -File build-launcher.ps1 -Variant stock    # 完全不改上游默认值
```

脚本会：从 `orig/config.xml.orig` 还原（保证可重复、不叠加）→ 按变体打补丁并打印每一项的改动 → 前置检查 → `gradlew assembleRelease` → 拷到 `konka-c1pro/launcher/` → 算 SHA-256 → aapt2 验规格。

### 前置条件（本机已全部就位）

| 需要 | 状态 |
|---|---|
| JDK 17 | ✔ `~\tools\jdk-17.0.13+11`（上游要求 JDK 17） |
| Android SDK **platform 34** | ✔ 已装（`platform-34-ext7_r03.zip`，60.3 MB，`android.jar` 26,361,808 B，API 34 / ext 7） |
| **build-tools 34.0.0** | ✔ 已装（`build-tools_r34-windows.zip`，55.6 MB，AGP 8.5.2 默认要它） |
| Gradle 8.9 | ✔ wrapper 自动下载（130 MB，`services.gradle.org`） |
| AGP 8.5.2 + androidx | ✔ 走阿里云镜像 |
| `local.properties` | ✔ 脚本自动生成（`sdk.dir`） |

### 编译时踩的 4 个坑（都已在脚本/仓库里绕过）

1. **`git clone` 被重置** → 改走 `codeload.github.com/.../zip/refs/heads/main`（35.8 MB，497s）
2. **本机全局 `~/.gradle/init.gradle` 注入了阿里云镜像**，和上游 `settings.gradle` 的 `RepositoriesMode.FAIL_ON_PROJECT_REPOS` 冲突，报 `repository 'maven' was added by initialization script` → 改 `settings.gradle` 为 `PREFER_SETTINGS` 并把阿里云镜像搬进去（**实测 40-490ms，对比 dl.google.com 下 60MB 要 608s**）。原文件备份为 `settings.gradle.orig`
3. **PowerShell 5.1 的 `Set-Content -Encoding UTF8` 会加 BOM**，Groovy 编译器报 `Unexpected character: '?' @ line 1, column 1` → 必须用 `[IO.File]::WriteAllText(..., [Text.UTF8Encoding]::new($false))` 写无 BOM
4. **备份文件 `config.xml.orig` 放在 `res/values/` 里**，aapt2 报 `The file name must end with .xml` → 备份必须放在 **res 树外面**（已移到 `konka-c1pro/launcher/orig/`）

---

## 8. 装完怎么调

长按 **Settings** 磁贴 → 菜单里有：

- **Launcher settings**：Apps per row（4/5/6/7）、Rows below dock（0-3）、Dock band opacity（100/70/50/30%）、Clock（系统/12/24 小时）、Wallpaper（单张/无/主题默认）、**Animations on/off**、**Advanced effects**（tile lift / icon zoom / 平滑环境色过渡，注释说「may use more memory」）、Open on start、Follow theme（重置全部）
- **Native settings**：厂商自己的设置页
- **Module cards**：任何 TV App 可以声明自己的磁贴（`docs/specs/card.md`）—— **C1Pro Key 可以声明一个磁贴**，从桌面直接进
- **Edit dock** / **Reorder apps**（OK 拿起、方向键移动、Back 放下）
- **Restart…**（打开系统电源菜单）
- **Choose default home**（打开 Android 的桌面选择器 —— 这是最省事的切换/回滚方式）

**回滚**：`Choose default home` 选回原厂桌面即可；或
```bash
python agent.py $H enable <原厂桌面包名>
python agent.py $H exec "cmd package set-home-activity --user 0 <原厂桌面>/.MainActivity"
```

**时钟屏保**（可选）：
```bash
python agent.py $H exec "settings put secure screensaver_components com.gathin.tvhome/.ClockDream"
python agent.py $H exec "settings put secure screensaver_enabled 1"
```

**支持简体中文**（31 种语言之一，跟随系统语言）。

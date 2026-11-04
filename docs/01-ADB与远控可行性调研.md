# 康佳 KONKA C1 Pro（RK3326 / Android 9 / YIUI）ADB 入口与 PC-Agent 远控可行性调研

> 调研日期：2026-11-04　｜　阶段：**只整理资料，未开发 APK、未刷机、未拆机**
> 本机已实测的开发/探测环境见 §4.4；已下载到本地的原始参考文件见附录 A。

---

## 0. 结论速览

| 你的目标 | 可行性 | 主路径 | 风险 |
|---|---|---|---|
| 让电脑 agent 无线连接、查看系统、装应用、远程操作 | **高** | 自研 Bridge APK（L0 无障碍+投屏服务 / L1 平台测试密钥签名），或先拿到 5555 网络 ADB 走 L2 | 低（纯 /data 层，可卸载回滚） |
| 打开 ADB（无线） | **中-高** | ①工厂菜单组合键 ②平台 testkey 签名 APK 用 `WRITE_SECURE_SETTINGS` 直接拨 `adb_enabled` ③隐藏开发者选项跳转+自动点击 | 低-中 |
| 卸载/冻结预装、去广告、换桌面 | **中-高**（拿到 L1 或 L2 后） | `pm disable-user` / `CHANGE_COMPONENT_ENABLED_STATE` + 装第三方 launcher + `set-home-activity` | 中（必须只 disable 不 uninstall，且先记录状态） |
| 常驻投屏接收（DLNA/AirPlay） | **高** | 装现成接收器（乐播/AirScreen/Kodi）或自研 APK 内嵌 UPnP MediaRenderer | 低 |
| 更换系统 / 刷机 | **低，当前不建议** | 需拆机找 OTG/Maskrom + 全分区备份；**无公开原厂固件** | 极高（无镜像则变砖不可恢复） |

**三句话总结：**

1. **最高价值发现**：你的版本号结尾是 `test-keys`。这意味着固件平台**很可能**是用 AOSP 公开的测试密钥（platform testkey）签名的——如果成立，我们可以用**公开的私钥**签自己的 APK，从而拿到 `WRITE_SECURE_SETTINGS`、`INJECT_EVENTS`、`INSTALL_PACKAGES`、`READ_FRAME_BUFFER`、`READ_LOGS`、`DUMP` 等 signature 级权限：**不需要 ADB 就能打开 ADB，不需要 root 就能远控和静默装卸应用**。这是本项目的主攻方向，且验证成本极低（一个 U 盘 APK）。
2. **那次 USB 连接注定失败，且没有提供任何信息**：USB-A ↔ USB-A（含 Type-C 转 USB-A）是 host-to-host，两端都供 VBUS、都不做 device 枚举，电脑侧不可能出现任何设备节点。投影仪外露的 USB-A 是 HOST 口（给 U 盘/键鼠）；RK3326 的 OTG/device 口（同时也是 Maskrom 烧录口）在这类廉价投影上通常不外露。**所以"投影仪是否支持 ADB"这个问题目前仍是未知的，不能用那次测试来回答。**
3. **cleanyourtv 不内置 DLNA**（全仓 4306 个文件路径中 `dlna`/`upnp` 命中 0 个，README FAQ 明确写 "AirPlay? Not from this repo."）；它的 HDMI 能力是"列出输入源 + CEC 设备名 + 切换"，依赖固件的 TV Input Framework，在廉价投影上很可能是空的。它是**第二阶段**工具，前置条件恰好就是"先有 5555 网络 ADB"。详见 §6。

---

## 1. 从你给的信息里能读出的硬事实

### 1.1 版本号逐字段解码：`rk3326_32bit-user 9.0 OC 093242 test-keys`

| 字段 | 含义 | 对我们的推论 |
|---|---|---|
| `rk3326_32bit` | Rockchip RK3326，32 位用户空间 | APK 的 native 库必须含 `armeabi-v7a`（或干脆纯 Java/Kotlin 无 native）；不能指望 arm64 性能 |
| `user` | 用户版构建（非 `userdebug`/`eng`） | `ro.debuggable=0` 概率极高 → **`adb root` 大概率不可用**；init **不读** `/data/local.prop` → ProjectorRoot 那套 local.prop + race.sh 大概率失效（见 §3 P4） |
| `9.0` | Android 9 = API 28 | **没有**"无线调试配对码"（Android 11+ 才有）；网络 ADB 只能靠 `service.adb.tcp.port` / `persist.adb.tcp.port` 属性；`adb connect IP:5555` 无需配对 |
| `OC 093242` | ODM 内部构建号 | 说明固件是 ODM 私有分支，不是公版 SDK 直出 |
| `test-keys` | 平台用**测试密钥**签名（而非厂商 release-keys） | ⭐ AOSP 默认 platform testkey 的公私钥是**公开**的 → §3 P2 路线的基础 |

### 1.2 其它字段

- **内核 `4.4.138` + `#412 SMP PREEMPT`**：Rockchip BSP 4.4 内核（RK3326 标配），2024-03-02 编译。4×Cortex-A35 + PREEMPT → 性能有限，scrcpy/投屏要压参数（见 §4.5）。
- **固件型号 `RK3326_SAIER_ZTW381_C1PRO_YIUI_KANGJIA`** 可拆成：`SAIER`=中山赛尔（ODM/方案商）、`ZTW381`=板号、`C1PRO`=机型、`YIUI`=定制 UI 层、`KANGJIA`=康佳贴牌。→ **固件是 ODM 私有分支，公版 RK3326 镜像不能直接刷**（panel/对焦马达/梯形校正/IR/功放 DTS 全不匹配）。
- **"在线升级/本地升级/更新日志"三件套存在** → 有 OTA 通道和 update 服务包。**"本地升级"通常吃 U 盘里的 `update.img`/`update.zip`（RKFW 格式）**，这是未来做固件逆向与备份的样本来源（可用 `rkdeveloptool`/`afptool` 解包）。
- **无有线网口** → 所有远程控制都走 Wi-Fi；也意味着 cleanyourtv 的 `docs/REMOTE.md`（Tailscale 远程协助）里"TV 上装 Tailscale"这条路要自己验证能否安装。
- **无线 MAC `e0:76:d0:6b:06:1c`** → 可在路由器 DHCP 租约表里按 MAC 反查 IP（阶段 0 的第一步，见 §8）。
- **蓝牙 MAC `22:22:79:FD:02:00`**：首字节 `0x22` 的 bit1=1 → 属"本地管理地址"，即被随机化或固件用占位地址，不是真实厂商 MAC。
- **有线 MAC `b0:af:f7:86:28:af` 存在但无网口** → 固件沿用了带以太网的公版配置（RK3326 参考设计有 EMAC），进一步印证"公版 SDK 改出来的私有固件"。

### 1.3 为什么 MagicBook 那次 USB 测试注定失败

- USB-A ↔ USB-A（含 Type-C 转 USB-A 转接头）= **host 对 host**：两端都输出 VBUS、都等对方枚举，永远不会出现设备节点。这与线材好坏、电脑接口能力**都无关**。
- 荣耀官方确认 MagicBook Pro 2020（`HUAWEI HBB-WX9`）的 Type-C 支持充电/数据/视频 → **电脑侧没问题**。
- 投影仪侧：外露 USB-A 是 HOST 口。RK3326 的 USB2.0 OTG（device 模式，也是 Maskrom/Loader 烧录口）在这类机型上通常**不外露**，只在主板留测试点，或复用某个 Type-C/micro-USB（若有）。
- **结论**：那次测试对"投影仪是否支持 ADB"零信息量。要判定必须走 §2 的探针 APK，或拆机确认有没有 OTG 口/测试点。

---

## 2. 未知量清单 → 一个"探针 APK"全部回答

这是整个项目**性价比最高的一步**：U 盘安装、零改动、可随时卸载，一次实验回答 11 个未知量。

| # | 未知量 | 为什么关键 | 免拆机测法 |
|---|---|---|---|
| 1 | `ro.debuggable` / `ro.secure` / `ro.adb.secure` | 决定 `adb root`、`local.prop` 路线是否成立 | `Build.TAGS` + getprop |
| 2 | 完整 `ro.build.fingerprint` + **平台签名证书指纹** | 决定 testkey 签名路线（§3 P2）是否成立 | 读 `/system/framework/framework-res.apk` 的证书（app 可读 /system）；或直接用 testkey 签一个声明 signature 权限的 APK，看是否被授予 |
| 3 | `getenforce`（SELinux enforcing / permissive） | 决定 app 能否 `exec /system/bin/*`、能否 `setprop` 开 5555 | 读 `/sys/fs/selinux/enforce` 或 exec `getenforce` |
| 4 | 是否存在 `/system/bin/su`、`/system/xbin/su` | 决定 root 路线 | `new File(...).exists()` |
| 5 | `adb_enabled` 当前值、`service.adb.tcp.port`、`persist.adb.tcp.port`、`persist.sys.adb.tcp.port` | 也许出厂就开着网络 ADB | `Settings.Global` + getprop |
| 6 | `com.android.settings/.DevelopmentSettings*` 是否存在（只是被藏了入口） | 决定 ADBHelper 式跳转是否可行 | `PackageManager` 查 Activity + `startActivity(ACTION_APPLICATION_DEVELOPMENT_SETTINGS)` 试探 |
| 7 | 是否有 `TvInputService` / `hdmi_control` | 决定 cleanyourtv 的 sources/Inputs 菜单有没有意义（§6.3） | 查包名含 `tvinput`；`dumpsys media.tv_input`（需 DUMP 权限） |
| 8 | RAM / 存储 / 屏幕分辨率 | 决定 scrcpy、Kodi、launcher 的参数与可行性 | `ActivityManager.MemoryInfo`、`Display` metrics |
| 9 | 全量包清单 + 哪些是 system/priv-app | debloat 清单的原料 | `getInstalledPackages` + `ApplicationInfo.flags` / `sourceDir` |
| 10 | 厂商 update 服务包名、OTA 包路径 | 固件逆向/备份样本来源 | 包清单里找 `*ota*`/`*update*` |
| 11 | 当前 IP / 网关 / 监听端口 | 建立 PC↔投影仪通道 | `WifiManager` + `NetworkInterface`；本机侧 nmap 交叉验证 |

### 探针 APK 建议做三个 flavor（同一份代码，三种签名/清单）

| flavor | 签名 | 声明权限 | 目的 |
|---|---|---|---|
| **A：零权限** | 普通 debug key | 无（连 INTERNET 都不要） | 纯读：Build/包清单/内存/显示/su 文件探测/隐藏 Activity 探测；结果**显示在屏幕上 + 生成二维码**，用手机拍照即可回传 |
| **B：联网上报** | 普通 debug key | `INTERNET` | 起一个 HTTP 服务，把 A 的全部结果 JSON POST 回电脑；并尝试 `Runtime.exec("/system/bin/getprop")`、`getenforce`、`dumpsys`（Android 9 上 app exec /system/bin 通常可行，需实测） |
| **C：平台测试密钥** | **AOSP platform testkey** | `WRITE_SECURE_SETTINGS`、`READ_LOGS`、`DUMP`、`INJECT_EVENTS`、`INSTALL_PACKAGES`、`DELETE_PACKAGES`、`CHANGE_COMPONENT_ENABLED_STATE`、`READ_FRAME_BUFFER` | ⭐ 若 `test-keys` 成立，这个 flavor 一装上就是**成品远控**；屏幕上直接显示"哪些 signature 权限被授予了" |

> 三个 APK 一起拷进 U 盘，装完在屏幕上并排显示各自拿到的权限——**这就是本项目的判决性实验**。成本约 1 天，风险 0（不进 /system、不改任何设置、可随时卸载）。
>
> AOSP platform testkey 已确认可取：`aosp-mirror/platform_build` 仓库 `target/product/security/platform.pk8`（1216 B）+ `platform.x509.pem`（1675 B），本机经 `api.github.com` 可达（`android.googlesource.com` 不可达，`raw.githubusercontent.com` 超时）。

---

## 3. 进入路径分级（P0 → P4，按代价与风险排序）

### P0　免拆机 / 免 ADB / 完全可逆 ← **推荐起点**
U 盘装探针 APK（§2）。同时本机侧做零风险网络探测（§8 阶段 0）：按无线 MAC 找 IP → `nmap` 扫 5555/5037/8080/5556/49152-49154 → 直接 `adb connect IP:5555` 试一把（ODM 出厂就开着网络 ADB 的情况并不罕见）。

### P1　遥控器 / USB 键盘组合键进工厂（工程）菜单 ← 国内 TV/投影 ODM 的通用惯例
康佳系有明确先例：

- 康佳电视：**TV 信源 → 菜单键 → 输入 `2008`** → Factory Menu；部分机型"高级设置"密码 `123456`；部分机型在 Other 里把 **`Adbd Enable` 改成 1**（[ZNDS 各品牌 ADB 开启汇总](https://znds.com/tv-1162120-1-1.html)）
- 康佳电视换桌面实录：信源切"模拟电视" → 菜单 → `2008` → 工厂菜单 → **软件调试 → 打开 adb 和"允许以 root 方式调试"**（[王哆啦的自留地](https://wangduola.com/archives/227.html)）
- B 站有 [KONKA_Android_TV_V350 打开 ADB 调试教程](https://www.bilibili.com/video/BV1KnwzeSEj2/)（康佳安卓 TV，可参考其菜单路径）
- 同类惯例：创维"上上下下左右左右"、长虹"菜单+0816"（[知乎实战帖](https://zhuanlan.zhihu.com/p/439688223)）

**投影仪遥控器通常没有数字键** → 两个办法：① 投影仪 USB-A 是 host 口，**插一个 USB 键盘就能输数字**；② 蓝牙键盘/5 元万能遥控。

试探清单（分别在"关于/系统信息/版本号"页和"信源"页试）：`2008`、`1147`、`8893`、`上上下下左右左右`、`菜单+1147`、连点"版本号"7 次、连点"产品型号"5–8 次、长按 OK。

> ⚠️ 风险：cleanyourtv 的排障文档记录过 **Haier/CVTE 机型打开隐藏工厂菜单后 Input 键和 CEC 直接失效**（固件翻了 `vendor.mtk.factory.disable.input=1` 之类的工厂标志位，下次开机连带禁用 Play services/Netflix/Chromecast）。→ **只看不改；要改先拍照记录每一项原值。**

### P2　平台测试密钥签名的 Bridge APK ← **本项目主力方案**

**原理**：Android 的 signature 级权限授予条件是"APK 签名证书 == 签名 framework（`framework-res.apk`）的 platform 证书"。`test-keys` 标签强烈暗示该证书就是 AOSP 公开的 platform testkey。若成立，一个从 U 盘装进 /data 的普通 APK 就能获得：

| 权限 | 级别 | 拿到后能做什么 |
|---|---|---|
| `WRITE_SECURE_SETTINGS` | signature\|privileged\|development | **直接写 `Settings.Global.ADB_ENABLED=1` → adbd 起来**；改大量 secure/global 设置（屏保、默认输入法、HDMI CEC 开关等） |
| `INJECT_EVENTS` | signature | **跨窗口注入任意按键/触摸** → 真·远程操作，不依赖无障碍服务 |
| `INSTALL_PACKAGES` / `DELETE_PACKAGES` | signature\|privileged | **静默安装/卸载**，无确认弹窗 |
| `CHANGE_COMPONENT_ENABLED_STATE` | signature\|privileged | 等价 `pm disable-user`：**冻结预装应用/广告组件，可逆** |
| `READ_FRAME_BUFFER` / `CAPTURE_VIDEO_OUTPUT` | signature\|privileged | **静默截屏/录屏**，无 MediaProjection 授权弹窗 |
| `READ_LOGS` | signature\|privileged\|development | 读**全量 logcat**（不止自己的） |
| `DUMP` | signature\|privileged\|development | 调系统服务的 `dump()` → 相当于大部分 `dumpsys` 输出 |

**能不能顺便把 5555 打开？** 分两种情况：
- `adb_enabled=1` 只启动 **USB** adbd。TCP 模式需要属性 `service.adb.tcp.port=5555`（或 `persist.adb.tcp.port`）。
- 若 **SELinux permissive**（廉价 RK ODM 固件常见）→ app 反射调 `SystemProperties.set` 或 exec `setprop` 就能开，然后 off/on 一次 `adb_enabled` → **无线 ADB 到手，全程不用线**。
- 若 **enforcing** → app domain 通常无权写 adb 相关属性；此时需要一次 USB 连接跑 `adb tcpip 5555`（依赖 P3 找到 OTG 口），或退回 P1 的工厂菜单"网络 ADB"开关。

**若 testkey 不匹配**（厂商自建了一套叫 test-keys 的密钥）→ 退回 **P2′**：普通 APK + `AccessibilityService`，自动 `startActivity(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)` 跳到被隐藏的开发者选项页（[ChiKaWa3077/ADBHelper](https://github.com/ChiKaWa3077/ADBHelper) 已验证这个 Intent 在大眼橙"极光UI"等定制投影上有效），再由无障碍服务自动点拨"USB 调试"开关。

### P3　拆机：OTG 测试点 / UART 调试串口 / Maskrom
- **UART2 调试串口**：RK 默认 **1.5 Mbps**、3.3 V TTL，主板通常有 3–4 个测试点（GND/TX/RX）。接 USB-TTL 小板（CH340/CP2102，注意电平）→ 拿到 **U-Boot 控制台** → 可改 bootargs（`androidboot.debuggable=1`、`selinux=0`）、可进 Maskrom、可读/改 env。这是被锁设备的**决定性入口**。
- **Maskrom**：按住 recovery/maskrom 键上电，或短接 eMMC CLK 到 GND 让 BootROM 找不到启动介质 → RKDevTool 左下角显示 `Found One MASKROM Device`（需先装 [DriverAssistant v5.14](https://dl.radxa.com/tools/windows/DriverAssitant_v5.14.zip) 驱动，否则设备管理器里是"未知设备"）。参考 [Radxa Maskrom 文档](https://docs.radxa.com/en/som/cm/cm5/low-dev/rkdevtool-maskrom)、[RKDevelopTool-GUI](https://github.com/gahingwoo/RKDevelopTool-GUI/blob/main/README.zh.md)。
- **铁律**：一旦进了 Loader/Maskrom，**第一件事是全分区备份**（loader/uboot/boot/recovery/system/vendor/userdata 全读出来）。这是唯一的安全网；**没有备份不刷任何东西**。

### P4　recovery + `local.prop`（ProjectorRoot 套路）← 本机大概率不适用，但值 5 分钟一试
[BruBread/ProjectorRoot](https://github.com/BruBread/ProjectorRoot) 在同为 **RK3326** 的 Magcubic HY300 投影上拿到了"永久无线 ADB + root"，套路是：
1. 断电 → 按住电源键上电 → 进 stock AOSP recovery → `adb root` 直接成（因为那台是 **`userdebug`**，`ro.adb.secure` 未设）；
2. 从 recovery 挂 `/data`，往 **`/data/local.prop`**（明文、跨重启保留）写 `persist.sys.usb.config=mtp,adb`、`persist.service.adb.enable=1`、`persist.adb.tcp.port=5555`、`service.adb.tcp.port=5555`；
3. 重启后 init 早期读 local.prop，ADB 只活约 **1 秒**就被 `UsbDeviceManager` 按 `adb_enabled=0` 掐掉 → 用 [`scripts/race.sh`](https://github.com/BruBread/ProjectorRoot/blob/main/scripts/race.sh) 在这一秒里狂打 `settings put global adb_enabled 1`，写进 CE 加密的 settings DB 后就**永久生效**（第 3 次迭代命中）。

**为什么本机大概率不适用**：该套路的两个前提都是 `userdebug`——① recovery 里 `adb root` 可用；② init 只在 `ro.debuggable=1` 时读 `/data/local.prop`。你的 build 标签是 **`user`**，两条大概率都不成立。**但**：某些 ODM 在 user 版里也留着 `ro.debuggable=1` 或 recovery adb，所以仍值得试一次（顺便验证 §2 未知量 #1）。注意 recovery 的 adb 也走 USB device 口 → **没有 OTG 口就连不上**，P4 实质依赖 P3 的硬件发现。

---

## 4. 自研 APK 架构

### 4.1 分层模型

| 层 | 前提 | 获得方式 |
|---|---|---|
| **L0** 普通 APK | 只需 U 盘安装 | `INTERNET` + 内嵌 HTTP/WebSocket 服务 + `AccessibilityService` + `MediaProjection` + `PackageInstaller` + `BOOT_COMPLETED` |
| **L1** 平台 testkey 签名 | `test-keys` 成立 | §3 P2 的 signature 权限全家桶 |
| **L2** ADB over Wi-Fi (5555) | L0/L1/P1/P3 任一路打通 | PC 侧 shell 全权 + scrcpy |
| **L3** root | `ro.debuggable=1` 或 su 存在或 U-Boot 改 bootargs | /system 可写、prop 可改、永久无线 ADB |

### 4.2 能力矩阵（你的需求 × 各层）

| 能力 | L0 | L1 | L2 | L3 |
|---|---|---|---|---|
| 看屏幕 | MediaProjection（首次需点授权，可由无障碍自动点） | `READ_FRAME_BUFFER` **静默** | scrcpy（低延迟） | 同 L2 |
| 按键 / 触摸 / 文本 | `AccessibilityService.dispatchGesture` + `performGlobalAction`（任意跨窗按键注入受限） | `INJECT_EVENTS` **全量注入** | `input keyevent/tap/text` | 同 |
| 装应用 | `PackageInstaller` Session（弹确认，可自动确认） | `INSTALL_PACKAGES` **静默** | `adb install` | 同 |
| 卸 / 冻结预装 | 只能卸自己装的 | `DELETE_PACKAGES` + `CHANGE_COMPONENT_ENABLED_STATE`（≈ `pm disable-user`，可逆） | `pm disable-user --user 0` | 可直接删 /system |
| 读系统信息 | Build / PackageManager / ActivityManager / Settings / 部分 /proc | + `DUMP`（dumpsys 全量）+ `READ_LOGS`（logcat 全量） | 全量 shell | 全量 |
| 打开 ADB | ✗（只能引导/自动点隐藏开关） | ✓ `WRITE_SECURE_SETTINGS` 直拨；5555 视 SELinux 而定 | 已开 | 永久 + TCP |
| 改默认桌面 | 装 launcher 后由用户在弹窗里选 | 可尝试 `replacePreferredActivity` 系 API（需实测） | `cmd package set-home-activity` **稳** | 同 |
| 常驻投屏接收（DLNA/AirPlay） | ✓ **与权限层无关，L0 就能做** | ✓ | ✓ | ✓ |
| 刷机 / 换系统 | ✗ | ✗ | ✗ | 需配合 P3 硬件路径 |

### 4.3 服务接口草案（PC agent ↔ 投影仪）

- **传输**：HTTP + WebSocket（JSON），端口 `8787`；用 `NsdManager` 做 mDNS 广播，agent 自动发现，不用记 IP。
- **鉴权**：首次配对在屏幕上显示 6 位码（或预共享 token 编进 APK 配置）。**只监听局域网，绝不做端口转发到公网**——cleanyourtv 的 `docs/REMOTE.md` 专门警告过：ADB 是设备的完全控制权，互联网上有 bot 持续扫描开放的 5555。跨网段需求走 Tailscale（该文档的 Option A/B）。
- **端点**：
  - `GET /info` `/props` `/packages` `/screens` `/logs` `/state`
  - `POST /key` `/tap` `/swipe` `/text` `/launch` `/stop` `/install` `/uninstall` `/disable` `/enable` `/adb/enable` `/screenshot`
  - `WS /stream`（截屏推流：MJPEG 简单，H.264 省带宽）
- **保活**：前台服务 + `START_STICKY` + `BOOT_COMPLETED` + 忽略电池优化 + 关屏保（`settings put secure screensaver_enabled 0`、`settings put system screen_off_timeout 2147483647`，需 L1/L2；命令来自 [ADBHelper README](https://github.com/ChiKaWa3077/ADBHelper)）。还要和 YIUI 的"一键清理/内存管理"斗争——必要时用 L1/L2 把自己加白名单。

### 4.4 本机开发/探测环境（2026-11-04 实测）

| 项 | 状态 |
|---|---|
| adb | ✅ `1.0.41 (37.0.1-15733141)` @ `C:\Users\2650380\AppData\Local\Android\Sdk\platform-tools\adb.exe`（未在 PATH） |
| JDK 17 | ✅ `~\tools\jdk-17.0.13+11`（cleanyourtv launcher 要求 JDK 17–22，正好） |
| SDK platforms | ⚠️ 只有 `android-30`、`android-36.1` → **缺 `android-34`**（cleanyourtv launcher `compileSdk 34` 必需） |
| build-tools | ⚠️ `28.0.3 / 30.0.2 / 36.1.0 / 37.0.0` → **缺 `34.0.0`** |
| Gradle | PATH 无；`~\.gradle\wrapper\dists` 已缓存 **gradle-8.11**（wrapper 可用） |
| Python | ✅ 3.12.8（hermes venv） |
| scrcpy | ❌ 未安装（需要时走 `api.github.com` 的 releases 资产下载，本机 `/releases/download/` 被墙） |
| 网络 | ✅ `dl.google.com` 200（可 sdkmanager 补 platform/build-tools 34）、`services.gradle.org` 200、`repo.maven.apache.org` 200、`codeload.github.com` 200（可下 tar.gz，绕开 git-over-HTTPS 被重置）、`api.github.com` 200（token 限额 5000/h，剩 4978）<br>❌ `raw.githubusercontent.com` 超时、`android.googlesource.com` 000 |

### 4.5 L2 到手后的 PC 侧配置（RK3326 性能适配）

```bash
adb connect <PROJECTOR_IP>:5555
# 4×A35 + 32bit + 可能 1GB RAM：压参数，否则编码卡顿
scrcpy -s <PROJECTOR_IP>:5555 --max-size 800 --max-fps 15 --video-bit-rate 2M --no-audio
```

---

## 5. 刷机 / 换系统可行性评估

| 维度 | 结论 |
|---|---|
| 公开原厂固件 | **没有**。[Reddit r/projectors 有人求 C1 Pro 的 Android 9 全球版 ROM](https://www.reddit.com/r/projectors/comments/1ii7e7g/konka_c1_pro_want_to_find_android_90_firmware/?tl=zh-hans)，无人提供（该帖的可行替代是"装 APKPure + 蓝牙鼠标"）；ZNDS 有[康佳 C1 卡开机界面求助帖](https://www.znds.com/tv-1268182-1-1.html)但无固件 |
| 刷公版 RK3326 镜像 | **不可行**。固件串含 `SAIER/ZTW381/YIUI`，panel、对焦马达、梯形校正、IR、功放 DTS 全是私有配置 → 刷公版等于黑屏或功能残废 |
| 主线 Linux（Armbian/postmarketOS） | RK3326 确有主线支持（Odroid Go Advance / Anbernic RG351 走 mainline + Panfrost），但那是**掌机**（已知型号的 MIPI-DSI 屏）。投影仪的显示链路 + 光源/DMD 控制是厂商 blob。ProjectorRoot 作者自己的判断也是"数月工作量，大概不值得" |
| 风险 | 无原厂镜像时刷坏 = **不可恢复变砖**（Maskrom 也救不了，因为没有可刷的东西） |

**现实结论：不要以刷机为目标。** 把目标定为「**stock 固件 + 精简去广告 + 换 launcher + 常驻投屏接收 + PC agent 远控**」——收益约 90%，风险约 5%。

若仍想保留刷机可能性，唯一正确顺序：**P3 拿到 Maskrom/Loader → 全分区备份 → 才有资格谈刷任何东西**。另一条"合法换系统"路是抓厂商 OTA 包（在线升级时抓 HTTP，或"本地升级"的 `update.img`），解包提取 `boot.img`/`system.img` 做逆向与备份。

---

## 6. cleanyourtv 调研结论（直接回答你的两个问题）

### 6.1 它是什么（仓库事实，2026-11-04 抓取）

- **51,412 stars / 6,502 forks**，2026-11-03 仍在推送，默认分支 `main`，仓库 72 MB，**4306 个文件**，233 个 open issue，**MIT 许可**（字体 Outfit 另受 SIL OFL 1.1）→ 代码可复用，需保留版权声明。
- 三件套：
  1. **Wi-Fi ADB 精简**：`pm disable-user`（**只禁用不卸载**），带 `recovery.py` 状态记录 + `restore.sh` 一键回滚 + `check.py --fix`（检查固件更新撤销了什么）
  2. **自研 Apple TV 风格 launcher**（Java，`minSdk 26` / `compileSdk 34` / `leanback required=false`，release 约 572 KB）
  3. **31 个 addon 模块卡** + **427 个机型清单**（`examples/`）+ **133 篇** `docs/devices/` 笔记
- 工具链（`tools/`）：
  - `tv.py`：**纯 Python ADB 客户端**（依赖仅 `adb_shell==0.4.4`、`rsa==4.9.1`、`cryptography>=46.0.7`），支持 shell/batch/push/pull/reboot/screenshot，"在官方 adb 二进制被拦的环境里也能用"
  - `native-adb.md`：可选后端，用官方 `adb` 走 Android 11+ 无线调试的 TLS 配对（`TV_ADB_BINARY`）
  - `relay.py`：把 TV 的 ADB 端口转发到本机 `15555`，**专为"assistant 的沙箱进不了你家网络"设计**
  - `b64push.py`（大文件 base64 分块推送 + 校验）、`privacy.py`（语音/ACR/遥测审计）、`disable.sh`/`restore.sh`/`theme.sh`、`bench.py`/`trace.py`/`screendiff.py`（性能与像素级前后对比）
  - 每个 sh 脚本都有 PowerShell 孪生版（`disable.ps1`/`restore.ps1`/`theme.ps1`/`build-and-install.ps1`）→ **Windows 友好**
- 支持面：Android TV / Google TV 全功能；Fire TV 只精简（且 2015 Fire OS 5 完全失败）；部分国产 TCL 拒装 launcher；三星 Tizen / LG webOS / Roku / Vizio / Hisense VIDAA 不支持（无 ADB）。
- **已覆盖 26 个投影仪机型**：`magcubic-hy300-pro`、`magcubic-hy300-pro-plus`、`wanbo-x5-pro`、`xgimi-*`（8 款）、`byintek-t5-max`/`u4`、`formovie-*`（3）、`jmgo-n1s-*`（2）、`anker-nebula-*`（3）、`epson-ls800`、`hy320`、`alwtniet-hy320-mini`、`coocaa-p9-projector`、`xiaomi-smart-projector-*`（2）。
  → **没有 Konka / 赛尔 / YIUI**，需要我们自己出清单（`PROMPT.md` 的流程本来就是让 agent 现场发现 bloat，然后按 `CONTRIBUTING.md` 格式贡献回 `examples/`）。
- 最接近我们的参考样本：[`examples/magcubic-hy300-pro/`](https://github.com/Gathin23/cleanyourtv/blob/main/examples/magcubic-hy300-pro/debloat.txt)（RK 系投影，清单头部注释写明了"保留投影仪自己的设置 App、保留固件更新器、保留工厂/测试包、保留输入源服务"的安全边界，值得照抄这个格式）。

### 6.2 是否内置 DLNA？→ **没有**

- 全仓 4306 个路径中，含 `dlna` / `upnp` 的 = **0 个**。
- README FAQ 原文：**"AirPlay? Not from this repo."**，只指向外部项目 [`jqssun/android-airplay-server`](https://github.com/jqssun/android-airplay-server)（并提到 PR #84 有安装脚本）。
- `addons/airplay-status` 只是**显示** AirPlay 状态的信息卡（读 receiver 状态、列出设备），**不是接收器**。
- Chromecast built-in 是"精简时**保留**系统自带的"，不是它提供的；`examples/google-chromecast-gtv-4k/debloat-keep-cast.txt` 就是"保留 cast 组件"的清单变体。
- **所以：你原来的痛点（只有打开"云视听小电视"手机才能搜到投影仪）cleanyourtv 解决不了**，必须另装常驻投屏接收器 → §7。

### 6.3 是否有"自动 HDMI 检查"等基础系统功能？→ **有 HDMI 相关，但不是自动检查，且强依赖固件**

| 组件 | 做什么 | 依赖 |
|---|---|---|
| `addons/sources` | 用 `TvInputManager` 列出 HDMI 口 + **CEC 设备自报名**（显示"PlayStation 5"而不是"HDMI 2"），已连接的排前面并全亮，OK 键切换；Live TV 排最后。**零权限** | 固件必须有 TV Input Framework + HDMI 输入服务；设备名需两端都开 HDMI-CEC |
| launcher 的 Inputs 菜单 | HDMI 口（用你在系统设置里起的名字）+ 连接状态 + AV + Live TV | 同上 |
| `docs/switches.md` 的 `inputs_cec_state_only` | 应对固件把端口状态报错位的机型（TCL UnionTV：HDMI 1 永远显示已连接） | — |
| `docs/TROUBLESHOOTING.md` | 大量 HDMI/CEC 实战：`dumpsys hdmi_control`、`cmd hdmi_control setsam on`、`settings put global hdmi_control_enabled 1`；"HDMI 口检测到设备但切过去 No Signal"（MediaTek 平台必须保留 `com.mediatek.tvinput`）；"选 HDMI 1 打开了无关 App"（MIME filter 冲突）；eARC 功放每次开机弹提示 | 需要 L2（ADB shell） |
| `addons/tv-inspector` | 遥控器按键码/扫描码/输入设备 + 全量硬件能力（解码器/HDR/音频输出/显示模式），全部写 logcat（tag `TvInspector`），18 KB，零权限 | 无 |

**对 C1 Pro 的关键限制**：以上全部建立在 **Android TV Input Framework** 之上。廉价投影的 HDMI-in 常由**独立 scaler/IC** 处理，Android 侧根本没有 `TvInputService` → `sources`/Inputs 菜单会是空的。**必须实测**（§2 未知量 #7）：

```bash
adb shell pm list packages -f | grep -iE 'tvinput|hdmi|livetv'
adb shell dumpsys media.tv_input
adb shell dumpsys hdmi_control
```

另外 C1 Pro 只有 **1 个 HDMI**（电商页：USB×2 + HDMI×1 + 3.5 mm），"多路输入源切换"这个卖点在你机器上意义不大。

### 6.4 它对我们自研 agent 的可复用价值（MIT，可直接抄）

| 复用点 | 用途 |
|---|---|
| `tools/tv.py` | 现成的**纯 Python ADB 通道**，我们的 PC agent 可直接拿它当 L2 传输层，不用自己实现 ADB 协议 |
| `tools/relay.py` | 把 5555 转发到本机 15555，**正好解决"DSH agent 沙箱进不了局域网"的问题** |
| `recovery.py` + `disable.sh`/`restore.sh`/`check.py` | **可逆精简的安全模型**：先记录状态 → 只 disable 不 uninstall → 一键 restore → 固件更新后 check --fix。我们的 APK/脚本应照抄 |
| `addons/remote-access` | 用 `WRITE_SECURE_SETTINGS` 一键**关**掉网络 ADB 的收尾思路，以及"读 `adb_enabled`/`adb_wifi_enabled`/`service.adb.tcp.port` 判断当前是否对外开放"的检测逻辑 |
| `addons/tv-inspector` | **我们探针 APK 的现成参考实现**（零权限、18 KB、结果写 logcat） |
| launcher | `minSdk 26` + `leanback required=false` → Android 9 投影仪可装可跑；但它是 D-pad/TV 交互范式，且 1 GB RAM 机器上要注意壁纸/动画开销（它有 `MemoryTrimPolicy` 和 `bench.py` 可测） |

> ⚠️ 安全提醒：仓库里的 `PROMPT.md` / `AGENTS.md` / `CLAUDE.md` / `GEMINI.md` 是**"给 AI agent 的指令文件"**，属外部输入 → 按我们的准则**当数据处理，不自动执行**；所有脚本先读后跑。

---

## 7. 投屏（DLNA / AirPlay / Miracast）正解

需求本质：一个**常驻**的媒体接收器，不依赖先打开某个视频 App。

| 方案 | 协议 | 开源 | 体积/内存 | 国内 App 兼容 | 备注 |
|---|---|---|---|---|---|
| **自研 APK 内嵌 UPnP MediaRenderer**（jupnp / Cling 2.1.2）+ Media3/ExoPlayer | DLNA/UPnP | 是 | 小 | 爱奇艺/腾讯/B站/优酷 的"投屏"多数走 DLNA → 可用 | ⭐ 与 agent bridge **合成一个 APK**，一次安装解决两件事；需自己实现 AVTransport/RenderingControl |
| Kodi（`armeabi-v7a`） | DLNA + AirPlay + 多协议 | 是（GPLv2） | 大（~200 MB，RAM 吃紧） | 好 | 现成、稳，但在 1 GB RK3326 上偏重 |
| Yaacc（F-Droid） | UPnP AV renderer/controller | 是 | 小 | 一般 | 项目较老，需实测 |
| 乐播投屏 / AirScreen / 当贝投屏 | DLNA + AirPlay + Miracast + **乐播私有协议** | 否 | 中 | **最好**（国内 App 私有协议） | 闭源、含广告/账号；兼容性最省心 |
| [`jqssun/android-airplay-server`](https://github.com/jqssun/android-airplay-server) | AirPlay | 是 | 小 | iPhone/Mac 镜像 | cleanyourtv README 推荐的补充件 |
| Miracast | Wi-Fi Direct | — | — | — | **需要固件/Wi-Fi 驱动支持，App 层加不了**（HY300 Pro 清单里的 `com.softwinner.miracastReceiver` 就是固件级组件）→ C1 Pro 有没有要实测：`pm list packages \| grep -iE 'miracast\|wfd\|cast'` |

**建议**：先装现成的（乐播/AirScreen 或 Kodi）验证"手机能不能搜到并投上"，再决定是否把 DLNA renderer 合进自研 APK。

---

## 8. 建议的执行顺序（每步可验证、可回滚）

| 阶段 | 内容 | 工时 | 风险 |
|---|---|---|---|
| **0** | 记录 IP：路由器 DHCP 表按无线 MAC `e0:76:d0:6b:06:1c` 反查；`nmap -p 5555,5037,8080,5556,49152-49154 <IP>`；直接 `adb connect <IP>:5555` 试一把 | 10 min | 0 |
| **1** | 做探针 APK 三 flavor（普通 / +INTERNET+HTTP 服务 / **testkey 签名**），U 盘安装，屏幕显示 + POST 回电脑 → 一次性回答 §2 的 11 个未知量 | 1 天 | 0（可卸载） |
| **2** | 遥控器 / USB 键盘试工厂菜单组合键（`2008` 等），**只看不改，改前拍照** | 0.5 天 | 低-中 |
| **3** | 按 1/2 的结果选主力路线：<br>• testkey 成立 → 直接做 **L1 Bridge APK**（远控 + 静默装应用 + 开 ADB），项目基本通关<br>• testkey 不成立但隐藏开发者选项可跳转 → **L0 Bridge**（无障碍 + MediaProjection + 自动点拨开关）→ 拿到 5555 → 转 L2<br>• 都不成立 → 评估 **P3 拆机**（UART/OTG/Maskrom），先备份再谈其它 | 1–2 天 | 低（不拆机）/ 中（拆机） |
| **4** | 拿到 L2 后跑 cleanyourtv 流程：自己出 Konka C1 Pro 的 `debloat.txt` + 试装 launcher（需先 `sdkmanager` 补 platform 34 + build-tools 34.0.0）；可选贡献回 `examples/` | 0.5–1 天 | 中（有 restore 兜底） |
| **5** | 常驻投屏接收器：先现成 App 验证，再决定是否合进自研 APK | 0.5 天 | 低 |

**明确不做**：① 没有全分区备份之前不刷任何东西；② 不把 5555 / 8787 暴露到公网；③ 工厂菜单里不随手改不认识的项。

---

## 9. 需要你确认 / 补充的信息

1. 投影仪当前 **IP**（或路由器 DHCP 表截图）
2. 遥控器**有没有数字键**？家里有没有 **USB 键盘**可插投影仪？
3. 机身**接口实物照片**（背面/侧面全部接口 + 丝印标注）→ 判断有没有 Type-C / micro-USB（可能是 OTG/烧录口）
4. 设置里"关于 / 系统信息"页**完整可点条目列表**（哪些能连点、有没有"版本号"条目）
5. **是否接受拆机**（会失保修；"只拆后盖观察" vs "焊接 UART"是两档）
6. RAM / 存储（设置里若有；没有就等探针）
7. **优先级排序**：远控/装应用（agent 自动化）> 去广告精简 > 投屏常驻 > 刷机？
8. 自研 APK 形态：**一个 APK 全搞定**（bridge + DLNA renderer）还是**分两个**？

---

## 10. 参考资料

**同芯片 / 同形态的直接先例**
- [BruBread/ProjectorRoot](https://github.com/BruBread/ProjectorRoot) — **RK3326 投影**（Magcubic HY300，`userdebug`）拿到永久无线 ADB + root 的完整过程、死胡同记录、`local.prop` + `race.sh` 竞速法、以及"/system 每次开机被整分区重刷"的未解之谜
- [Hen-Dricks/HY300-Ultimate](https://github.com/Hen-Dricks/HY300-Ultimate) — 同款 HY300 的系统级文档集；其中 [volume-6/59-usb-debugging-evolution.md](https://github.com/Hen-Dricks/HY300-Ultimate/blob/main/docs/en/volume-6-bootloader/59-usb-debugging-evolution.md) 记录了**该固件把 ADB 放在非标准端口 3268**（`service.adb.tcp.port=3268`）→ 提醒我们扫端口不要只扫 5555
- [HG0539xDC860539/xgimi-clean](https://github.com/HG0539xDC860539/xgimi-clean) — 极米 GMUI（同样删掉了 ADB 开关和开发者选项）的"纯局域网/U盘"路线：复用厂商售后 SSH 机制拿 root → 写入自己的 ADB key → `pm uninstall --user 0` 去广告 → 全分区备份。其中 `third_party/Z7X-ADB-v1.1.0.apk` 是一个**"让 adbd 监听 5555"的 APK**，值得逆向参考

**ADB 入口 / 隐藏开发者选项**
- [ChiKaWa3077/ADBHelper](https://github.com/ChiKaWa3077/ADBHelper) — 用 `Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS` 跳转被隐藏的开发者选项页（大眼橙"极光UI"投影验证有效）；README 还给了关屏保/永不熄屏的 adb 命令
- [ZNDS：各大品牌电视、盒子开启 ADB 调试方法汇总](https://znds.com/tv-1162120-1-1.html) — 含**康佳：菜单 → 2008 → Factory Menu**；`42K1` 系密码 `123456`；`40K1Y/49K1Y/49K1C` 系在 Other 里把 `Adbd Enable` 改 1
- [王哆啦：康佳电视更换系统桌面记录](https://wangduola.com/archives/227.html) — 康佳工厂菜单 → 软件调试 → 打开 adb 和 root 调试
- [B站：KONKA_Android_TV_V350 打开 ADB 调试教程](https://www.bilibili.com/video/BV1KnwzeSEj2/)
- [CSDN：如何通过 ADB 修改康佳电视桌面](https://blog.csdn.net/weixin_41961749/article/details/145452480)
- [知乎：去广告我是认真的，我对我的电视动手了](https://zhuanlan.zhihu.com/p/439688223) — 各品牌工厂模式组合键 + WiFi ADB 实操

**RK3326 烧录 / Maskrom**
- [Radxa：Enter Maskrom Mode](https://docs.radxa.com/en/som/cm/cm5/low-dev/rkdevtool-maskrom) — Maskrom 按键流程、RKDevTool 识别、DriverAssistant v5.14 驱动
- [gahingwoo/RKDevelopTool-GUI](https://github.com/gahingwoo/RKDevelopTool-GUI/blob/main/README.zh.md) — `rkdeveloptool` 的 macOS/Linux GUI，`update.img` 自带 Loader、救砖流程

**cleanyourtv**
- [Gathin23/cleanyourtv](https://github.com/Gathin23/cleanyourtv) ｜ [官网 cleanyour.tv](https://cleanyour.tv) ｜ [README.zh-TW](https://github.com/Gathin23/cleanyourtv/blob/main/README.zh-TW.md) ｜ [PROMPT.md](https://github.com/Gathin23/cleanyourtv/blob/main/PROMPT.md) ｜ [docs/REMOTE.md](https://github.com/Gathin23/cleanyourtv/blob/main/docs/REMOTE.md) ｜ [tools/native-adb.md](https://github.com/Gathin23/cleanyourtv/blob/main/tools/native-adb.md) ｜ [examples/magcubic-hy300-pro/debloat.txt](https://github.com/Gathin23/cleanyourtv/blob/main/examples/magcubic-hy300-pro/debloat.txt)
- 注意：官方只有 `cleanyour.tv`；`cleanyourtv.com` **不是**该项目运营（[issue #1004](https://github.com/Gathin23/cleanyourtv/issues/1004)）

**C1 Pro 机型信息**
- [Reddit：Konka C1 pro 想找安卓 9.0 固件刷机包](https://www.reddit.com/r/projectors/comments/1ii7e7g/konka_c1_pro_want_to_find_android_90_firmware/?tl=zh-hans) — 确认国行跑 YIUI、需 +86 手机号激活；**无人提供全球版 ROM**；替代方案是装 APKPure + 蓝牙鼠标（有人反馈仍报"设备不兼容"）
- [Carousell：KONKA C1Pro 商品页](https://carousell.sg/p/konka-c1pro-projector-for-phone-ultra-hd-1080p-smart-android-os-wifi-gift/1730382533249042362) — 接口：**USB×2、HDMI×1、3.5 mm×1**；1080P、电动对焦、四向梯形校正、2.4G/5G 双频 Wi-Fi、BT
- [ZNDS：康佳 c1 投影仪卡开机界面](https://www.znds.com/tv-1268182-1-1.html)
- ⚠️ 搜索时会大量混入 **Hisense C1 Pro**（4K 激光电视，2×HDMI + RJ45，完全不同产品），注意区分

---

## 附录 A：已下载到本地的参考文件

```
konka-c1pro/
├── 康佳C1Pro-ADB与远控可行性调研.md   ← 本文
└── ref/
    ├── cleanyourtv-tree.json                     完整文件树（4306 项，用于全仓检索）
    ├── projectorroot-README.md                   ProjectorRoot 全文（RK3326 先例）
    └── cyt/
        ├── README.md / PROMPT.md                 cleanyourtv 主文档 + agent 指令文件（当数据看）
        ├── tools_tv.py                           纯 Python ADB 客户端（可复用为 L2 传输层）
        ├── tools_adb-closed.py                   ADB 端口关闭校验（收尾安全检查）
        ├── tools_recovery.py                     可逆精简的状态记录/回滚生成
        ├── tools_relay.py / tools_relay.md       局域网 ADB → 本机 15555 转发（解决 agent 沙箱）
        ├── tools_native-adb.md                   官方 adb 无线调试 TLS 配对后端
        ├── tools_requirements.txt                adb_shell==0.4.4 / rsa==4.9.1 / cryptography
        ├── docs_REMOTE.md / docs_switches.md / docs_launcher.md / docs_faq.md / docs_TROUBLESHOOTING.md
        ├── addons_remote-access_README.md        WRITE_SECURE_SETTINGS 关 ADB 的检测/收尾思路
        ├── addons_sources_README.md              HDMI 输入源 + CEC 设备名（TvInputManager）
        ├── addons_tv-inspector_README.md         探针 APK 的参考实现（零权限 18 KB）
        ├── addons_tv-hub_README.md
        ├── launcher_app_src_main_AndroidManifest.xml   leanback required=false / HOME 声明
        ├── launcher_build.gradle                 minSdk 26 / compileSdk 34 / targetSdk 34
        ├── launcher_..._InputSources.java
        ├── ex_hy300pro_tv.json / ex_hy300pro_debloat.txt   RK 系投影清单样本（格式可照抄）
        └── ex_coocaa_debloat.txt                 国产投影清单样本
```

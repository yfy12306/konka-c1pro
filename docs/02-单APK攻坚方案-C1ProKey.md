# 单 APK 攻坚方案：「C1Pro Key」——破解隐藏 ADB + 常驻远控

> 目标（用户 2026-11-04 确认）：**一个 app**，装到投影仪上，**攻破被隐藏的 ADB**，并提供电脑 agent 远控。
> 约束：**不拆机**；投屏不是重点；刷机不是重点；设备为私人所有、离线、无服务器。
> 前置调研见 [康佳C1Pro-ADB与远控可行性调研.md](康佳C1Pro-ADB与远控可行性调研.md)。

---

## 0. 核心思路

一个 APK，内部**五个阶段自动逐级升级**，每阶段的结果**实时显示在投影画面上**（因为没有屏幕回传通道，屏幕就是唯一的调试输出），同时通过 HTTP 上报给电脑。

```
Stage 0 侦察（零权限，纯读）
   │  ← 判定 testkey 是否成立 / SELinux 是否 permissive / 有无 su / 5555 是否已在听
   ├─ Stage 1 平台测试密钥签名 → 拿 signature 权限（WRITE_SECURE_SETTINGS 等 8 项）
   ├─ Stage 2 打开 ADB 的 7 条并行尝试（每条之后用 /proc/net/tcp 验证）
   ├─ Stage 3 无障碍兜底（自动跳转隐藏页 + 自动点拨开关 + 自动确认弹窗）
   ├─ Stage 4 自制 OTA zip（若 OTA 证书 == AOSP testkey）→ 不拆机拿 /system 写入
   └─ Stage 5 常驻远控服务（无论前面成败都启动，能力按已获权限自动降级）
```

**为什么 Stage 0 是关键**：它能在**不改动任何东西**的前提下，判定后面四条路各自是否成立。判据是几个可以硬编码的证书指纹常量（见 §1.1）。

---

## 1. Stage 0：侦察清单（零权限，纯 Java）

### 1.1 判决性探测：两个证书指纹

本机已从 `aosp-mirror/platform_build` 取到 AOSP 公开测试密钥（`konka-c1pro/keys/`），并算出指纹：

| 密钥 | 用途 | SHA-256（DER） | SHA-1 |
|---|---|---|---|
| **platform** | 签 `framework-res.apk` → 决定 **signature 权限**能否拿到 | `c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8` | `27196e386b875e76adf700e7ea84e4c6eee33dfa` |
| **testkey**（= releasekey） | 进 `otacerts.zip` → 决定 **自制 OTA 包**能否被 recovery 接受 | `a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc` | `61ed377e85d386a8dfee6b864bd85b0bfaa5af81` |
| media | 参考 | `465983f7791f2abeb43ea2cbdc7f21a8260b72bc08a55c839fc1a43bc741a81e` | — |
| shared | 参考 | `28bbfe4a7b97e74681dc55c2fbb6ccb8d6c74963733f6af6ae74d8c3a6e879fd` | — |

探测实现（**都不需要任何权限**）：

```java
// ① 平台证书：framework 包自己的签名就是 platform cert
PackageInfo pi = pm.getPackageInfo("android", PackageManager.GET_SIGNATURES);
byte[] der = pi.signatures[0].toByteArray();          // == 证书 DER
String sha256 = sha256Hex(der);                        // 与 c8a2e9bc... 比对

// ② 交叉验证：直接解析 framework-res.apk
PackageInfo fai = pm.getPackageArchiveInfo("/system/framework/framework-res.apk", GET_SIGNATURES);

// ③ OTA 证书：/system/etc/security/otacerts.zip（app 可读 /system）
ZipFile z = new ZipFile("/system/etc/security/otacerts.zip");
// 逐个 entry 用 CertificateFactory.getInstance("X.509") 解析 → sha256Hex(cert.getEncoded())
// 与 a40da80a... 比对；A/B 设备则改看 /system/etc/security/ota 或 payload 公钥
```

**判定表：**

| ① 平台证书 | ③ OTA 证书 | 结论 |
|---|---|---|
| == AOSP platform testkey | == AOSP testkey | 🎯 **两条最强路径全通**：Stage 1 拿 signature 权限 + Stage 4 自制 OTA 拿 /system 写入 |
| == AOSP platform testkey | 厂商自有 | Stage 1 通（足够完成"开 ADB + 远控 + 静默装应用"），Stage 4 放弃 |
| 厂商自有 | == AOSP testkey | Stage 1 不通 → 走 Stage 3 无障碍；但 Stage 4 可用（自制 OTA 装 priv-app，一步到位拿 privileged 权限，比 Stage 1 更强） |
| 厂商自有 | 厂商自有 | 只剩 Stage 3（无障碍自动拨隐藏开关）+ Stage 2 的 exec/工程 Activity 尝试 |

### 1.2 其余探测项

| 探测项 | 实现 | 判定意义 |
|---|---|---|
| **所有 LISTEN 端口** | 读 `/proc/net/tcp` + `/proc/net/tcp6`，解析 `st==0A` 的行 | ⭐ 也许 5555 **或 3268**（HY300 系固件用的非标准端口）已经在听 → 直接 `adb connect` 就完事 |
| SELinux 模式 | 读 `/sys/fs/selinux/enforce`（1 字节）；失败则 exec `/system/bin/getenforce` | `0`/Permissive → app 可 `setprop` → **不用任何签名权限就能开 5555** |
| 全量属性 | exec `/system/bin/getprop`（一次 dump 全部）；失败则反射 `android.os.SystemProperties.get` 逐个取 | `ro.debuggable`、`ro.secure`、`ro.adb.secure`、`ro.build.fingerprint`、`ro.build.version.security_patch`、`service.adb.tcp.port`、`persist.adb.tcp.port`、`persist.sys.adb.tcp.port`、`ro.build.selinux`、`ro.factory.*` |
| ADB 开关现值 | `Settings.Global.getInt(cr, "adb_enabled", 0)` | 已是 1 → 只差 TCP 端口 |
| su / busybox / 工程二进制 | `File.exists()` 遍历 `/system/bin/su`、`/system/xbin/su`、`/sbin/su`、`/system/bin/busybox`、`/vendor/bin/su`；并**列全** `/system/bin`、`/system/xbin`、`/vendor/bin`、`/system/sbin` 目录 | 有 su → 直接 root 路线；有 sshd/telnetd → 厂商售后通道（xgimi-clean 的先例） |
| init rc 里的开关 | 读 `/init.rc`、`/init.*.rc`、`/system/etc/init/*.rc`、`/vendor/etc/init/*.rc`，grep `adb`/`tcp`/`engineer`/`factory`/`telnet`/`ssh`/`persist.` | 找厂商留的属性触发器（例如 `on property:persist.sys.factory.adb=1 → start adbd`） |
| **隐藏 Activity 靶子** | `getInstalledPackages(GET_ACTIVITIES \| GET_DISABLED_COMPONENTS \| MATCH_DISABLED_COMPONENTS)` → 过滤类名含 `engineer/factory/test/debug/adb/develop/hidden/setting` 的 Activity（含 disabled 的） | Stage 2/3 的自动点击目标清单 |
| 厂商 update app | 包名含 `update/ota/upgrade/fota`；列其 Activity/Service/Receiver；找它读的 U 盘路径 | Stage 4 的入口（"本地升级"吃 zip 还是吃 RKFW `update.img`） |
| TvInput / HDMI | 包名含 `tvinput/livetv/hdmi`；`pm.hasSystemFeature("android.software.live_tv")` | 顺带回答 cleanyourtv 的 sources/Inputs 菜单是否有意义 |
| 硬件 | `ActivityManager.MemoryInfo`、`Display.getRealMetrics`、`Build.SUPPORTED_ABIS`、`StatFs("/data")` | scrcpy / launcher / Kodi 参数 |
| 网络 | `WifiManager`（IP/网关/SSID）、`NetworkInterface` 全量 | 建 PC↔投影仪通道 |
| 全量包清单 | `getInstalledPackages(0)` + `ApplicationInfo.flags & FLAG_SYSTEM` + `sourceDir` | debloat 清单原料 |

> **Android 9 上 app 可读 `/system` 与 `/proc/net/tcp`**（Android 10 起才收紧 app exec `/system/bin` 二进制、Android 11+ 进一步限制）→ 这台机器正好在限制之前，侦察能力接近 shell。exec `/system/bin/getprop` 在 P 上通常可行，仍需实测（被 SELinux 拦就退回反射）。

---

## 2. Stage 1：平台测试密钥签名变体

同一份代码，第二个签名变体。`AndroidManifest.xml` 声明：

```xml
<uses-permission android:name="android.permission.WRITE_SECURE_SETTINGS"/>
<uses-permission android:name="android.permission.INJECT_EVENTS"/>
<uses-permission android:name="android.permission.INSTALL_PACKAGES"/>
<uses-permission android:name="android.permission.DELETE_PACKAGES"/>
<uses-permission android:name="android.permission.CHANGE_COMPONENT_ENABLED_STATE"/>
<uses-permission android:name="android.permission.READ_FRAME_BUFFER"/>
<uses-permission android:name="android.permission.READ_LOGS"/>
<uses-permission android:name="android.permission.DUMP"/>
```

启动时逐个 `checkSelfPermission` 并上屏：**"已授予 N/8"**。这一个数字就决定了整个项目的难度等级。

- 签名命令（`apksigner` 原生支持 pk8+pem，不用转 keystore）：
  ```
  apksigner sign --key keys/platform.pk8 --cert keys/platform.x509.pem \
             --out C1ProKey-platform.apk C1ProKey-unsigned.apk
  apksigner verify --print-certs C1ProKey-platform.apk   # 应显示 SHA-256 c8a2e9bc...
  ```
- **先不用** `sharedUserId="android.uid.system"`：虽然同签名可获 system uid（能力更强），但装不上/被拒的风险高，且 SELinux domain 变 `system_app` 未必更宽。等 Stage 1 的 8 项权限到手再说。

---

## 3. Stage 2：打开 ADB 的 7 条并行尝试

**全部自动跑，逐条记录成败与异常**；每条之后立刻读 `/proc/net/tcp` 检查 5555 与 3268 是否进入 LISTEN —— **这是唯一可信的成功判据**（不看返回值，看端口）。

| # | 手段 | 前提 | 说明 |
|---|---|---|---|
| 1 | `Settings.Global.putInt(cr, "adb_enabled", 1)` | Stage 1 的 `WRITE_SECURE_SETTINGS` | 启动 **USB** adbd；不拆机时对我们无用，但是第 2 条的前置 |
| 2 | 反射 `android.os.SystemProperties.set("service.adb.tcp.port","5555")` + `set("persist.adb.tcp.port","5555")`，再把 `adb_enabled` 0→1 重启 adbd | SELinux permissive，或 domain 有权写 adb 属性 | ⭐ **不拆机拿无线 ADB 的最短路径** |
| 3 | exec `/system/bin/setprop service.adb.tcp.port 5555` + `/system/bin/setprop ctl.restart adbd` | Android 9 允许 app exec /system/bin | 与 2 等价，绕过反射限制 |
| 4 | exec `/system/bin/settings put global adb_enabled 1` | 同上 | `settings` 命令自带 WRITE_SECURE_SETTINGS（shell uid）→ **即使 Stage 1 失败也可能成功** |
| 5 | 遍历 Stage 0 找到的工程 Activity，`startActivity` + 无障碍找文本含 `ADB`/`adb`/`调试`/`Adbd`/`网络` 的开关自动点拨 | Stage 3 的无障碍服务已启用 | 康佳系工厂菜单里有 `Adbd Enable`、"软件调试 → adb + root 调试" |
| 6 | `startActivity(Settings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS)` + 无障碍拨"USB 调试" | 该 Activity 未被删（ADBHelper 已在大眼橙投影验证） | RK ODM 常见：**开 USB 调试会顺带打开 5555** |
| 7 | 若 Stage 0 发现 su：`su -c 'setprop persist.adb.tcp.port 5555; settings put global adb_enabled 1; stop adbd; start adbd'` | su 存在 | 一步到位 + root |

**成功后的 PC 侧：**
```bash
adb connect <PROJECTOR_IP>:5555          # 或 :3268
adb devices                              # 若显示 unauthorized → 见下
```
- `unauthorized` 的处理：投影仪屏幕上会弹"允许 USB 调试吗？"→ 用 Stage 3 的无障碍服务**自动点"一律允许"**；若 `ro.adb.secure=0` 则根本不弹。
- 若走 USB（找到 OTG 口后）：`adb tcpip 5555` 一次即可转无线（重启失效，但 Stage 1/2 能重新打开）。

---

## 4. Stage 3：无障碍兜底（Stage 1 失败时的主力）

`AccessibilityService`（API 24+ 的 `dispatchGesture` 在 Android 9 可用）承担四件事：

1. **自动跳转**被隐藏的开发者选项 / 工程模式页（`ACTION_APPLICATION_DEVELOPMENT_SETTINGS`、`ACTION_DEVICE_INFO_SETTINGS`、Stage 0 枚举出的厂商 Activity）
2. **自动点拨**开关：`findAccessibilityNodeInfosByText("USB调试"/"ADB"/"Adbd Enable")` → 找同级 Switch/CheckBox → `performAction(ACTION_CLICK)`
3. **自动确认弹窗**：MediaProjection 授权、PackageInstaller 安装确认、"允许 USB 调试"RSA 授权 → 这样 L0 能力（截屏/装应用）也能全自动
4. **手势注入**：`dispatchGesture` 实现点击/滑动/长按；`performGlobalAction` 实现 HOME/BACK/RECENTS

> 无障碍服务需要用户在设置里手动开启一次（`Settings.ACTION_ACCESSIBILITY_SETTINGS` 可跳转）。这是 L0 路线唯一的一次人工操作，之后全自动。

---

## 5. Stage 4：自制 OTA zip —— 不拆机拿到 /system 写入

**前提**（Stage 0 已判定）：`otacerts.zip` 里的证书 == AOSP testkey（`a40da80a...`），且能进 recovery 或"本地升级"吃标准 OTA zip。

**为什么这条路强**：recovery 校验 OTA 包签名用的就是 `otacerts.zip`。若它是公开的 AOSP testkey，我们就能签一个**厂商 recovery 会接受**的升级包，从而在**不拆机、不用漏洞**的情况下写 `/system` —— 直接放一个 `priv-app`，拿到比 Stage 1 更强的 **privileged 权限**，并顺手把 `persist.adb.tcp.port=5555` 写进 `build.prop`。

**最小侵入原则（红线）**：
- **只新增文件，不替换任何原有文件**：仅 `package_extract_dir` 一个 `/system/priv-app/C1ProKey/` 目录
- 改动前把将被触碰的文件 `cp` 到 `/data/c1pro-backup/`
- **绝不碰** `boot` / `loader` / `uboot` / `misc` / `userdata` 分区
- 回滚 = 删掉那个目录（或刷回备份）

**updater-script（edify）骨架：**
```
ui_print("C1Pro Key: priv-app + adb tcp");
run_program("/system/bin/mkdir", "-p", "/data/c1pro-backup");
run_program("/system/bin/cp", "/system/build.prop", "/data/c1pro-backup/build.prop");
mount("ext4", "EMMC", "/dev/block/platform/ff290000.dwmmc/by-name/system", "/system");
package_extract_dir("system", "/system");
run_program("/system/bin/sh", "-c",
  "grep -q persist.adb.tcp.port /system/build.prop || echo 'persist.adb.tcp.port=5555' >> /system/build.prop");
run_program("/system/bin/sh", "-c",
  "grep -q ro.debuggable /data/c1pro-backup/orig.prop 2>/dev/null; true");
unmount("/system");
ui_print("done");
```
> 分区路径要先从 Stage 0 的 `/proc/mounts`、`/dev/block/by-name/` 列表确认（RK3326 常见是 `ff290000.dwmmc` 或 `ff300000.sdhci`），**不能照抄**。

**签名工具**：OTA zip 用 PKCS#7 签名，`apksigner` 不行，需要 AOSP 的 `signapk.jar`（源码在 `aosp-mirror/platform_build` 的 `tools/signapk/`，3 个文件，本机 JDK 17 可直接编译；依赖 BouncyCastle，可从 `repo.maven.apache.org` 取，已验证 200）。

**进 recovery**：断电 → 按住电源键（或音量+/OK）→ 上电；若 Stage 2 已拿到 ADB → `adb reboot recovery`。

**已知风险**：
- ProjectorRoot 在同为 RK3326 的板子上发现 **`/system` 的改动每次开机被整分区重刷**（追溯到 U-Boot 或更早的机制，作者未破解）。若 C1 Pro 也如此 → priv-app 会消失。对策：同时往 `/vendor/priv-app` 试；或改用 `/data/local.prop`（仅 `ro.debuggable=1` 时 init 会读）。
- edify 写错 → 卡 recovery（可重刷恢复，因为我们没碰 boot/loader）。

---

## 6. Stage 5：常驻远控服务（能力按已获权限自动降级）

| 能力 | 有 signature 权限（L1） | 只有无障碍（L0） | 有 ADB（L2） |
|---|---|---|---|
| 看屏幕 | `READ_FRAME_BUFFER` 静默截屏 | MediaProjection（无障碍自动点授权） | scrcpy |
| 按键/触摸/文本 | `INJECT_EVENTS` 全量注入 | `dispatchGesture` + `performGlobalAction` | `input keyevent/tap/text` |
| 装应用 | `INSTALL_PACKAGES` 静默 | PackageInstaller + 无障碍自动确认 | `adb install` |
| 卸/冻结预装 | `DELETE_PACKAGES` + `CHANGE_COMPONENT_ENABLED_STATE` | ✗ | `pm disable-user --user 0` |
| 读系统 | `DUMP`（dumpsys 全量）+ `READ_LOGS`（logcat 全量） | Build/PackageManager/ActivityManager/Settings + `/proc` | 全量 shell |
| 任意命令 | ✗（app uid 无 shell） | ✗ | ✓ |

**通道设计**
- HTTP + WebSocket（JSON），端口 `8787`；`NsdManager` 做 mDNS 广播 → agent 自动发现，不用记 IP
- 首次配对：屏幕显示 6 位码
- **只监听局域网，绝不做端口转发**（互联网上有 bot 持续扫 5555/常见端口）
- 端点：`GET /info /props /packages /ports /logs /state /stage`；`POST /key /tap /swipe /text /launch /stop /install /uninstall /disable /enable /adb/enable /screenshot /exec`（`/exec` 仅在 L2/L3 下可用）；`WS /stream`（MJPEG 推流）
- 保活：前台服务 + `START_STICKY` + `BOOT_COMPLETED` + 忽略电池优化 + 关屏保（`settings put secure screensaver_enabled 0`、`settings put system screen_off_timeout 2147483647`）
- **`/stage` 端点**：把 Stage 0–4 的完整探测结果与每条尝试的成败以 JSON 暴露 → 电脑 agent 直接读，不用拍照屏幕

**PC 侧 agent**
- 走 L0/L1：Python `httpx` + `websockets` 直连 8787
- 走 L2：直接复用 cleanyourtv 的 [`tools/tv.py`](https://github.com/Gathin23/cleanyourtv/blob/main/tools/tv.py)（纯 Python ADB 客户端，依赖仅 `adb_shell==0.4.4`/`rsa`/`cryptography`，本机 Python 3.12.8 可用）+ [`tools/relay.py`](https://github.com/Gathin23/cleanyourtv/blob/main/tools/relay.py)（把局域网 5555 转发到本机 15555，**正好解决 DSH agent 沙箱进不了局域网的问题**）

---

## 7. 构建与签名流水线（本机已具备，无需下载任何东西）

| 项 | 值 |
|---|---|
| 建议 SDK 配置 | `minSdk 26` / **`targetSdk 28`** / `compileSdk 30` —— 本机已有 `platforms/android-30` + `build-tools/30.0.2`，**零下载** |
| 为什么 targetSdk 28 | 与设备一致；避开 Android 10+ 对 app exec `/system/bin` 的限制、后台启动 Activity 限制、scoped storage —— 权限行为最宽松 |
| ABI | 纯 Java/Kotlin，无 native → 不用管 `armeabi-v7a` |
| 密钥 | 已下载到 `konka-c1pro/keys/`（platform.pk8/x509.pem、testkey.pk8/x509.pem、media、shared） |
| 两条构建路线 | ① **手工流水线**（最稳，不依赖网络）：`aapt2 compile/link` → `javac` → `d8` → `zipalign` → `apksigner`，全在 `build-tools/30.0.2` 里<br>② Gradle 8.11（已缓存于 `~\.gradle\wrapper\dists`）+ AGP（`dl.google.com` 200 可达） |
| 产出 | `C1ProKey-plain.apk`（debug key，Stage 0/3/5）+ `C1ProKey-platform.apk`（AOSP platform testkey，Stage 1/2）→ 两个都拷 U 盘 |
| 若后续要跑 cleanyourtv launcher | 需 `sdkmanager "platforms;android-34" "build-tools;34.0.0"`（`dl.google.com` 可达）+ JDK 17（已有） |

---

## 8. 判定树（Stage 0 结果 → 走哪条路）

```
读 /proc/net/tcp：5555 或 3268 已 LISTEN？
├─ 是 → 直接 adb connect，项目通关（进 L2）
└─ 否 → 平台证书 == c8a2e9bc…？
    ├─ 是 → 装 platform 变体 → 8 项权限到手？
    │   ├─ 是 → SELinux permissive 或 setprop 成功？
    │   │   ├─ 是 → 开 5555，通关（L1+L2）
    │   │   └─ 否 → L1 远控已可用（注入/静默装/截屏/dumpsys）；
    │   │            再试工程 Activity 里的"网络ADB"开关；
    │   │            仍不行 → OTA 证书 == a40da80a…？→ Stage 4 装 priv-app + 写 build.prop
    │   └─ 否（签名不匹配）→ 走 Stage 3 无障碍
    └─ 否 → OTA 证书 == a40da80a…？
        ├─ 是 → Stage 4 自制 OTA（比 Stage 1 更强：直接 priv-app）
        └─ 否 → 只剩 Stage 3 无障碍 + Stage 2 的 exec/工程 Activity；
                 若发现 su → 直接 root；
                 若全败 → 才考虑拆机（UART/OTG/Maskrom）
```

---

## 9. 红线（不可越）

1. **不碰** `boot` / `loader` / `uboot` / `misc` / `userdata` 分区
2. 改 `/system` 前**必备份**到 `/data/c1pro-backup/`，且**只新增文件、不替换原文件**
3. 工厂菜单**只看不改**；要改先拍照记录每一项原值（cleanyourtv 记录过 Haier/CVTE 机型打开隐藏工厂菜单后 Input 键与 CEC 直接失效的案例）
4. `5555` / `8787` **只监听局域网**，不做端口转发；不用时在 Stage 5 里提供一键关闭（参考 cleanyourtv `addons/remote-access` 的做法）
5. **内核 exploit 暂不使用**：CVE-2019-2215（binder UAF，影响 4.4 内核，2019-10 补丁）在这台 2024 年编译的 4.4.138 上可能仍未 backport，但失败会 kernel panic，**不拆机就无法救** → 留作最后手段，且必须先有 Stage 4 或全分区备份兜底
6. 没有全分区备份之前，**不刷任何第三方镜像**（无公开原厂固件 → 刷坏不可恢复）

---

## 10. 下一步（待你点头）

**第一步只做 Stage 0 探针**：单个 `MainActivity.java`（约 600–800 行）+ `AndroidManifest.xml`，两个签名变体，本机用 `build-tools/30.0.2` 手工流水线构建，产出 2 个 APK 拷 U 盘。

- 零权限、零改动、可随时卸载
- 装完在投影画面上直接显示判定结果（含"平台证书是否 == AOSP testkey"这个决定性答案），同时 `GET /stage` 让电脑读全量 JSON
- 拿到结果后，Stage 1–5 的代码范围就能精确确定，不用盲写

需要你提供：投影仪当前 IP（或路由器 DHCP 表按无线 MAC `e0:76:d0:6b:06:1c` 反查），以及一个 U 盘。

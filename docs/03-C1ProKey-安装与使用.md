# C1Pro Key —— 安装与使用说明

> 目标设备：康佳 KONKA C1 Pro 投影仪（RK3326 / Android 9 / API 28 / 32 位 / YIUI）
> 用途：装到投影仪上，让**电脑上的 agent** 无线连接、侦察系统、破解被隐藏的 ADB、远程控制、装卸应用、刷 OTA。
> **人的角色只有两个：把 APK 拷进 U 盘装上去；以及在完全没有网络时当一次"信息中转"（拔 U 盘或拍屏幕）。**

---

## 1. 交付物

| 文件 | 说明 |
|---|---|
| `C1ProKey-platform.apk` | ⭐ **先装这个**。用 AOSP 公开 platform testkey 签名（证书 SHA-256 `c8a2e9bc…2ab8`）。若固件真是 `test-keys`，它一装上就拿到 19 项 signature 权限，能直接开 ADB、静默装应用、静默截屏、注入按键 |
| `C1ProKey-plain.apk` | 普通 debug 签名的**同一份代码**。platform 变体装不上、或装上后 signature 权限为 0 时用它（走无障碍服务路线） |
| `agent.py` | 电脑侧 agent 客户端，**纯 Python 标准库，不用 pip install**，57+ 个子命令 |
| `make_ota.py` | 用 AOSP testkey 签一个 recovery 能接受的 OTA zip（probe 模式验签 / payload 模式真刷机） |
| `SHA256SUMS.txt` | 两个 APK 的校验和 |

两个 APK **包名相同**（`com.c1pro.key`），签名不同 → **不能互相覆盖安装**。换变体前要先卸载旧的（设置 → 应用 → C1Pro Key → 卸载）。

APK 规格：`minSdk 26` / `targetSdk 28` / `compileSdk 28`（**用 Android 9 的 android.jar 编译**，任何 API 29+ 的调用都会在编译期报错而不是在设备上 `NoSuchMethodError`）/ 纯 Java 无 native / 87 个类 / v1+v2+v3 三种签名方案全启用（对 ODM 定制安装器最友好）。

---

## 2. 安装（人做的全部事情）

1. 把 `C1ProKey-platform.apk` 拷到 U 盘（建议根目录）。
2. U 盘插到投影仪的 USB 口。
3. 用投影仪自带的**文件管理器**找到 APK，点击安装。
   - 若提示"禁止安装未知来源应用" → 按提示给文件管理器打开该开关，再回来装。
4. 装完**打开一次** C1Pro Key。
5. 打开后**什么都不用点**。它会自动：生成访问令牌 → 侦察系统 → 尝试打开辅助服务 → 关屏保/设常亮 → 起 HTTP 服务与 UDP 广播 → 跑 6 条开 ADB 的尝试 → 把报告写到 U 盘。全程约 1–3 分钟，屏幕实时滚动。
6. 屏幕顶部大字会显示 **`IP:端口  ADB:端口  UDP:端口`**，第二三行是判定摘要、能力等级和 **`token=xxxx`**。**记下 token**（agent 需要它；也会随 UDP 广播自动发给 agent）。
7. 如果屏幕弹出「开始录制或投放屏幕？」→ 用遥控器选**立即开始**（辅助服务已开启时会自己点）。不点也不影响其它功能，只是截屏走不了 MediaProjection 这条路。

> 装完就可以走开了。开机自启（`BOOT_COMPLETED`）、服务常驻、报告每 60 秒刷新（内容没变则不写盘，不磨 U 盘闪存）。

---

## 3. 三条信息出口（互相独立，断一条不影响另外两条）

| 出口 | 前提 | 怎么用 |
|---|---|---|
| **① 网络（首选）** | 投影仪和电脑在同一局域网 | `python agent.py discover` 自动发现（**令牌也随广播一起来**）；或看屏幕大字 IP，`python agent.py --host <ip> --token <tok> caps` |
| **② U 盘（次选）** | 完全不需要网络 | U 盘插回电脑，报告在 `<U盘>/Android/data/com.c1pro.key/files/`；`python agent.py usbrelay E:\Android\data\com.c1pro.key\files` |
| **③ 屏幕（兜底）** | 连 U 盘都读不到时 | 界面 25 秒无按键后每 6 秒自动翻页，走完 20 个板块后刷新数据再循环。用手机对着投影画面**录一段视频**即可把全部信息带回来 |

U 盘里的 6 个文件：

```
00-先看这个-判定结果.txt   ← 人看这个：判定结论 + 推荐路线 + 每条尝试的失败原因
report.json                ← agent 解析这个：全量结构化数据
report-log.txt             ← 完整运行日志
AGENT-README.txt           ← 全部 HTTP 接口说明（设备自己生成的，永远和固件同步）
packages.txt               ← 全部已安装包（系统/用户标记、是否已冻结）
props.txt                  ← 全部系统属性
```

---

## 4. 屏幕界面与遥控器按键

顶部常驻大字：`IP:HTTP端口  ADB:端口  UDP:端口` / 判定一行 / 能力一行 / `token=…`

20 个板块：`概览 · 判定 · 证书 · 权限 · ADB结果 · SELinux · 属性 · 端口 · 二进制 · 工程页靶子 · 系统包 · 用户包 · 硬件 · 网络 · 存储与报告 · 分区 · init.rc · 挂载表 · 操作指引 · 日志`

| 按键 | 作用 |
|---|---|
| ← / → | 上一页 / 下一页 |
| ↑ / ↓ | 上一个板块 / 下一个板块（能走完全部 20 个） |
| 数字 1-9、0 | 直接跳到第 1-10 个板块 |
| OK / ENTER | 重跑完整流程 |
| 菜单键 / M | 开关自动翻页 |
| A | 只跑开 ADB 的尝试 |
| E | 打开辅助服务（无权限时跳到无障碍设置页） |
| P | 拉起投屏授权 |
| S | 立刻把报告写到所有可写目录（含 U 盘） |
| W | 强制刷新当前板块 |
| R | 重跑完整流程 |

其中**「证书」和「判定」是判决性的**：

- 平台证书 SHA-256 是否 == `c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8`（AOSP platform testkey）→ 决定 signature 权限路线
- OTA 证书是否 == `a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc`（AOSP testkey）→ 决定"自制 OTA 包不拆机刷 /system"路线
- SELinux permissive / enforcing → 决定 app 能否直接 `setprop` 开 5555
- 有没有 `su` → 决定 root 路线
- 5555 / 3268 是否已在听 → 也许根本不用破解（**并且会用 ADB 协议握手确证那真的是 adbd**，不是别的服务占着端口）

---

## 5. agent 侧用法

### 5.1 发现设备

```bash
python agent.py discover                 # 监听 UDP 8788 广播（每 3 秒一个 JSON 包，含 token）
python agent.py scan --subnet 192.168.1  # 广播被路由器隔离时，扫 /24 网段的 8787
python agent.py --host 192.168.1.50 --token <tok> caps
python agent.py usbrelay E:\Android\data\com.c1pro.key\files   # 无网络，读 U 盘
```

### 5.2 标准工作流

```bash
H="--host 192.168.1.50 --token <tok>"

python agent.py $H caps          # ① 能力等级 + reconDone（先看这个）
python agent.py $H verdict       # ② 判决性结果与推荐路线
python agent.py $H summary       # ③ 人读的摘要
python agent.py $H auto          # ④ 一键完整流程（侦察→开辅助→调优→开ADB→写报告）
python agent.py $H adb_enable    # ⑤ 只跑开 ADB（异步，客户端自动轮询到出结果）
python agent.py $H watch         # ⑥ 持续观察能力变化

# ADB 打开后
adb connect 192.168.1.50:5555
adb devices
```

### 5.3 全部命令

**读取类（GET）**

| 命令 | 作用 |
|---|---|
| `caps` | 能力快照 + `reconDone` 标志（**侦察没跑完时各字段是空的，不能当成"没有"**） |
| `stage` | 全量 JSON 报告（默认带日志尾部 400 行） |
| `verdict` / `summary` | 判定结果（JSON / 纯文本） |
| `state` | 实时状态：能力、端口、前台 Activity、窗口树、辅助服务、投屏 |
| `props` / `packages` / `packages_json` / `ports` / `partitions` / `firmware` | 属性 / 包 / 端口 / 分区 / 固件与 OTA 信息 |
| `window` / `windows` | 当前界面节点树（含 bounds、clickable、checked）——**比截屏更精确，agent 据此决定点哪里** |
| `screenshot -o x.png` | 截屏（T1 SurfaceControl 静默 / T2 MediaProjection / T3 screencap） |
| `stream --fps 2 --frames 30 -o frames` | MJPEG 连续抓帧（上限 600 帧，客户端断开即停） |
| `logcat --n 500 --filter ""` / `dumpsys "activity activities"` | 日志 / 系统服务转储（输出封顶 4MB） |
| `file /system/build.prop` | 读文件（上限 32MB）；path 是目录时返回列表 |
| `files` / `installresults` / `sections` / `log` / `help` | 可写目录与报告文件 / 安装回调结果 / 屏幕板块名 / 运行日志 / 接口说明 |

**操作类（POST）**

| 命令 | 作用 |
|---|---|
| `auto` | 一键完整流程（异步，202） |
| `recon` | 只重跑侦察（异步） |
| `adb_enable [--aggressive] [--wait 120]` | 跑开 ADB 的 6 条尝试并轮询结果。`--aggressive` 才会跑 A7（盲写厂商 `persist.*` 属性，**有翻掉不可逆工厂标志位的风险**，且会先记录原值） |
| `adb_restore_props` | 回滚 A7 写过的属性 |
| `a11y_enable` | 用 `WRITE_SECURE_SETTINGS` 直接打开辅助服务（无需人工去设置里点） |
| `a11y_click "USB调试" [--switch-only] [--all]` | 按文本自动点击/拨开关。默认只点第一个命中（关键词常多处命中，全点会拨动多个开关） |
| `tune` | 关屏保、常亮、允许未知来源等一次性调优 |
| `screen_on` / `screen_auth` | 唤醒并常亮 / 拉起投屏授权（辅助服务会自动点「立即开始」） |
| `exec "getprop ro.debuggable" [--su]` | 执行 shell。`--su` 才会用 root 再跑一遍（默认不自动提权，避免 `exec reboot` 被以 root 重复执行） |
| `setprop service.adb.tcp.port 5555` | 设系统属性（`ctl.*` 只写属性不做读回校验） |
| `settings_put global adb_enabled 1` | 写 Settings（ns = global / secure / system） |
| `key HOME` / `key 4 --times 3` / `tap 500 300` / `swipe 100 500 900 500 --ms 300` / `text "hello"` | 远程控制（每次调用都返回"用了哪一级 + 是否真的成功"） |
| `launch com.xxx` / `stop com.xxx` / `disable com.xxx` / `enable com.xxx` / `uninstall com.xxx` | 应用管理。**对自身包名硬拒绝**（把自己卸了/冻结了 = 三个出口同时消失且无法远程恢复） |
| `upload 文件` / `install x.apk` | 推文件（上限 64MB）/ 推送并安装。安装返回 `committed=true, pending=true`，**真实结果要轮询 `installresults`** |
| `open dev\|a11y\|wifi\|settings\|about\|apps\|manage\|home\|display\|security\|date\|bluetooth\|storage\|battery` | 跳转系统页面（**白名单**，不接受任意 action；要启动任意组件用 `activity`） |
| `activity com.android.settings .DevelopmentSettings` | 启动任意 Activity（含被隐藏的工程页） |
| `reboot --to recovery\|bootloader` | 重启（**先返回响应再重启**，agent 不会只看到连接重置） |
| `ota_verify x.zip` | 校验 OTA 包签名（不重启，刷机前必做） |
| `ota_install x.zip --yes` | 刷入（先验签并把结果发回，再触发重启） |
| `backup boot` / `backup all` | 有 su 时 dd 备份分区。**30 分钟超时 + 按分区真实大小校验**，不一致就删掉残缺 .img；空间不够直接拒绝开始 |
| `report_save` | 立刻强制把报告写到所有可写目录（含 U 盘） |
| `shutdown` | 停止服务（收尾） |

---

## 6. 判定结果 → 下一步

| `caps.level` | 含义 | agent 该做什么 |
|---|---|---|
| `L3-root` | 发现并可用 su | `exec` 全权；`backup all` 先做全分区备份；再谈刷机 |
| `L2-adb` | ADB 端口已开且握手确证 | 电脑侧 `adb connect <ip>:5555`，之后 adb/scrcpy/cleanyourtv 全套工具可用 |
| `L1-platform-full` | 平台 testkey 生效，拿到 `INJECT_EVENTS` 等 | 已能远控+静默装应用+开 ADB；若 5555 还没开，试 `setprop` / `a11y_click` / `ota_verify`+`ota_install` |
| `L1-platform` | 有 `WRITE_SECURE_SETTINGS` 但无 `INJECT_EVENTS` | `a11y_enable` 打开辅助服务补齐输入；`adb_enable` 开 ADB |
| `L0-accessibility` | 只有无障碍 | `open dev` 跳隐藏开发者选项 → `a11y_click "USB调试" --switch-only` → 看 `ports` 里 5555 是否起来 |
| `L0-basic` | 什么权限都没有 | 只能侦察 + 屏幕/U盘出口。看 `verdict`：若 `otaIsAospTestkey=true` → 走自制 OTA；否则试遥控器工厂菜单（康佳系：信源→菜单→`2008`）或拆机 |

**⚠️ L0 层的诚实边界**：C1 Pro **没有触摸屏、只有遥控器**，YIUI 是 D-pad 界面。`AccessibilityService` 只能注入**坐标手势**和 HOME/BACK/RECENTS/音量，**不能注入任意 D-pad 按键**，而坐标点击对 D-pad 式 UI 往往无效。所以落到 L0 时"远控"实际很弱 —— `caps` 里的 `canInjectKeys` 与 `inputCaveat` 会如实说明这一点，不会假装能控制。真正的兜底只有拿到 `INJECT_EVENTS`（平台签名）或 shell。

**开 ADB 的尝试**（`adb_enable` 会逐条报告成败与原因）：

1. `Settings.Global.adb_enabled = 1`（需 `WRITE_SECURE_SETTINGS`）
2. 反射 `SystemProperties.set("service.adb.tcp.port","5555")` + `ctl.restart adbd` + 重拨开关
3. `exec setprop` + `stop/start adbd`
4. `exec settings put global adb_enabled 1`（settings 命令自带 shell uid 权限）
5. `su -c '…'`（若存在 su；三种 su 调用形式都试）
6. `cmd adb` / `service list | grep adb`（只读探测，不盲调事务码）
7. **A7（仅 `--aggressive`）**：扫描固件里所有名字含 adb/debug/factory 的 `persist.*` 属性，**先记录原值**再逐个置 1；可用 `adb_restore_props` 回滚

**成功判据有两层**：① 端口在 LISTEN（`/proc/net/tcp` 解析 + 127.0.0.1 主动 connect 双判据，任一成立即可）；② **发一个 A_CNXN 包做 ADB 协议握手**，对端回 `A_CNXN` 或 `A_AUTH` 才算真的是 adbd。只有两层都过才报 `success=true`。

---

## 7. 故障排查

| 现象 | 原因与处理 |
|---|---|
| 装不上 platform 变体 | 极少见。改装 `C1ProKey-plain.apk`；或先卸载旧的同包名应用 |
| signature 权限全 false，但「证书」板块显示平台证书匹配 | 说明装的是 plain 变体 → 卸载后装 platform 变体 |
| `discover` 找不到设备 | 路由器隔离广播 / 不同网段 → 用 `scan --subnet`，或看屏幕大字 IP 用 `--host` |
| 请求返回 401 | 令牌不对。令牌显示在屏幕顶部第三行，也在 UDP 广播里；`discover` 会自动采用 |
| HTTP 连不上但屏幕正常 | 8787 被占 → 服务自动往后试 10 个端口，**实际端口显示在屏幕顶部**并在广播里 |
| 截屏返回 503 | 三条路径都不可用 → `screen_auth` 拉起授权（辅助服务会自动点），或确认 `READ_FRAME_BUFFER` 是否拿到 |
| U 盘里没有报告 | 看屏幕「存储与报告」板块列出的实际可写目录；或按 S 键 / `report_save` 强制重写；U 盘插入后 3 秒也会自动写一次 |
| 辅助服务开不了 | 无 `WRITE_SECURE_SETTINGS` 时不能程序化开启 → 按 E 键，在设置里手动打开 C1Pro Key |
| 自动点击乱点 / 想停 | 白名单短词只做**全等**匹配，且窗口里出现"恢复出厂/清除数据/清除缓存/格式化/卸载/刷机/升级/更新/重启/wipe/erase/update/ota"任一词就**立即停手**。彻底关：`POST /a11y/autoclick?on=0` |
| `caps` 里全是 false | 看 `reconDone`：为 false 说明侦察还没跑完，此时读到的是空对象，**不是"真的没有"** |

---

## 8. 安全

- **默认强制令牌**：首次启动随机生成 18 位十六进制令牌并持久化（重启不变），只显示在屏幕与 UDP 广播里。所有 HTTP 请求都要带 `?token=` 或 `X-Token` 头。改令牌：`POST /token?set=xxx`（**需要带当前令牌**，别人无法清空你的令牌）。
- `/exec`、`/file`、`/install`、`/ota/install`、`/reboot` 等于设备的完全控制权 → **绝不把 8787 / 5555 端口转发到公网**（互联网上有 bot 持续扫描）。跨网段请用 Tailscale 之类私有链路。
- `ota_install` 需要 `confirm=YES-I-UNDERSTAND`（agent 侧 `--yes`），且**先验签通过才刷**。
- `backup` 会先检查目标目录剩余空间，不够就拒绝开始（否则会写满并留下残缺镜像）。
- 本工具**不会**主动写 `boot` / `loader` / `uboot` / `misc` / `userdata` 分区（`writeMiscRecovery` 存在于代码中但**没有暴露任何 HTTP 路由**，只能靠 root shell 手动调用）。
- `disable` 只冻结不卸载，`enable` 可还原；对自身包名硬拒绝卸载/冻结。
- 收尾：`POST /a11y/autoclick?on=0` → `POST /shutdown` → 需要时在系统设置里卸载。

---

## 9. 重新构建

```powershell
# 前置（本机已具备）：
#   %LOCALAPPDATA%\Android\Sdk\platforms\android-28\android.jar   ← 用它编译才能在编译期拦住 API 29+ 调用
#   %LOCALAPPDATA%\Android\Sdk\build-tools\30.0.2
#   ~\tools\jdk-17.0.13+11
#   konka-c1pro\keys\platform.pk8 + platform.x509.pem
powershell -ExecutionPolicy Bypass -File konka-c1pro\build.ps1
powershell -ExecutionPolicy Bypass -File konka-c1pro\tests\run_all.ps1   # 76 项离线自测
```

流水线：`aapt2 compile` → `aapt2 link`（生成 R.java）→ `javac`（`-source 8 -target 8 -bootclasspath android-28.jar`）→ `jar` → `java -cp lib/d8.jar com.android.tools.r8.D8 --min-api 26` → .NET ZipArchive 塞 `classes.dex` → `zipalign` → `java -jar lib/apksigner.jar sign`（v1+v2+v3）签两个变体。

**踩过的坑（都已绕过）**：
- build-tools 的 `d8.bat` / `apksigner.bat` 在缺 SDK `tools` 包（`tools\lib\find_java.bat`）时**静默 exit 0 什么都不做** → 必须直接调 `java` + jar
- 本机 PATH 上的 `java`（Oracle javapath shim）已损坏：`-version` 无输出、跑 d8 直接 `0xC0000005` 崩溃 → 必须用 JDK 17 全路径
- 含中文的 `.ps1` 必须带 UTF-8 BOM，否则 PowerShell 5.1 按 GBK 读会 ParserError
- `platform-28_r06.zip` 可从 `dl.google.com/android/repository/` 直接下载（75MB），解出 `android-9/android.jar` 即可

没有投影仪时验证 agent.py：

```powershell
python konka-c1pro\tests\mock_device.py 18788
python konka-c1pro\agent.py --host 127.0.0.1 --port 18788 caps
```

---

## 10. 已知边界（诚实说明）

- **不能保证一定打开 ADB**。6 条尝试全败是完全可能的（enforcing + user 构建 + 无 su + 平台证书非 AOSP testkey）。此时 APK 退化成一个**极强的侦察工具 + 三出口信息通道**，`adb_enable` 的逐条失败原因会告诉 agent 下一步该走哪条路（工程 Activity 自动点击 / 自制 OTA / 遥控器工厂菜单 / 拆机）。
- **L0 层在这台设备上很弱**（见 §6 的诚实边界）：无触摸屏 + D-pad 界面 + 无障碍不能注入按键。
- **不能刷 boot/loader**。`ota_install` 走厂商 recovery 的 OTA 通道，只能刷 recovery 接受签名的包；没有公开原厂固件时不要指望换系统。
- **自制 OTA 需要 `update-binary`**（edify 解释器，来自目标设备 recovery 镜像）。`make_ota.py probe` 模式**不需要**它——那个包只用来验签，判断这条路是否走得通；`payload` 模式必须提供，脚本会明确报错而不是生成一个刷不进去的包。
- **截屏在 1GB RAM 的 RK3326 上已做压缩**：MediaProjection 的 VirtualDisplay 上限 1280 宽、`maxImages=1`。agent 更该用 `window`（节点树）而不是截屏来"看"界面。
- **hidden API 反射**（`SystemProperties.set`、`InputManager.injectInputEvent`、`SurfaceControl.screenshot`）在 Android 9 的灰名单策略下可能失败——每一条都有兜底路径，失败会如实记进日志与返回值，不会假装成功。

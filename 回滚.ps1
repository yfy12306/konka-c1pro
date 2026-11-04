<#
.SYNOPSIS
  康佳 C1 Pro 一键回滚：还原被禁用的包、恢复原厂桌面、关掉去广告 DNS、可选卸载我们装的应用。

.DESCRIPTION
  配合 全流程.ps1 使用。回滚依据是**检查点文件**（全流程每禁一个包就记一行），
  所以还原是精确的，不会误动没碰过的包。

  三种运行模式，按设备还能不能通信自动降级：

    模式 A  HTTP 可达  → 走 C1Pro Key 的接口（最省事，不需要 ADB）
    模式 B  只有 ADB   → 走 adb shell（C1Pro Key 被禁/被卸时的后路）
    模式 C  都不可达   → **只打印人工救援步骤**，不假装能修

  模式 C 是极端情况兜底：本机无公开原厂固件，如果精简把系统弄到起不来且 ADB 也断了，
  唯一出路是拆机进 RK Maskrom 或用工厂菜单。脚本会把这两条路的具体操作打出来，
  而不是给一个假的"已修复"。

.PARAMETER Ckpt
  检查点文件路径（全流程.ps1 结束时打印的那个）。不给则自动取 checkpoint\ 下最新的一个。

.PARAMETER Uninstall
  连我们装的应用一起卸载（launcher / FongMi / MiracastReceiver）。默认不卸，只还原系统状态。
  **注意：C1Pro Key 自身永不卸载** —— 卸了就没有任何远程通道了。

.PARAMETER Force
  跳过"设备是否可达"的探测，直接按指定模式执行。

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File 回滚.ps1
  powershell -ExecutionPolicy Bypass -File 回滚.ps1 -Ckpt checkpoint\disabled-20261104-1930.txt -Host_ 192.168.1.50
  powershell -ExecutionPolicy Bypass -File 回滚.ps1 -Uninstall
#>
[CmdletBinding()]
param(
    [string]$Ckpt = '',
    [string]$Host_ = '',
    [string]$Token = '',
    [int]$Port = 8787,
    [switch]$Uninstall,
    [switch]$Force,
    [switch]$DryRun
)

$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Agent = Join-Path $Root "agent.py"
$CkptDir = Join-Path $Root "checkpoint"
$AdbExe = "$env:LOCALAPPDATA\Android\Sdk\platform-tools\adb.exe"
$ScrcpyAdb = Join-Path $Root "tools-dl\scrcpy-win64-v5.0.1\adb.exe"
if (-not (Test-Path $AdbExe) -and (Test-Path $ScrcpyAdb)) { $AdbExe = $ScrcpyAdb }

$env:PYTHONIOENCODING = 'utf-8'
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$Log = Join-Path $CkptDir "rollback-$stamp.log"
New-Item -ItemType Directory -Force -Path $CkptDir | Out-Null

function L([string]$m) {
    $line = "[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $m
    Write-Host $line
    Add-Content -Path $Log -Value $line -Encoding UTF8
}
function Ok([string]$m)   { Write-Host "  [OK]   $m" -ForegroundColor Green;  L "[OK]   $m" }
function Warn([string]$m) { Write-Host "  [WARN] $m" -ForegroundColor Yellow; L "[WARN] $m" }
function Bad([string]$m)  { Write-Host "  [FAIL] $m" -ForegroundColor Red;    L "[FAIL] $m" }

# ── 找检查点文件 ──
if (-not $Ckpt) {
    $latest = Get-ChildItem $CkptDir -Filter "disabled-*.txt" -EA SilentlyContinue |
              Sort-Object LastWriteTime -Descending | Select-Object -First 1
    if ($latest) { $Ckpt = $latest.FullName }
}

Write-Host ""
Write-Host ("=" * 78) -ForegroundColor Cyan
Write-Host "  康佳 C1 Pro 回滚" -ForegroundColor Cyan
Write-Host ("=" * 78) -ForegroundColor Cyan
L "检查点文件: $(if($Ckpt){$Ckpt}else{'(无 —— 说明没禁过任何包，或全流程没跑到精简那步)'})"
L "日志: $Log"

$pkgs = @()
if ($Ckpt -and (Test-Path $Ckpt)) {
    $pkgs = @(Get-Content $Ckpt -Encoding UTF8 | Where-Object { $_ -match '^[a-zA-Z][\w\.]+$' })
    L "待还原的包: $($pkgs.Count) 个"
} else {
    Warn "没有检查点文件，跳过""还原被禁包""这一步（其它步骤照做）"
}

# ── 探测设备可达性，决定走哪个模式 ──
$mode = 'C'
if (-not $Force) {
    L ""
    L "探测设备…"
    if (-not $Host_) {
        $d = & python $Agent discover 2>&1 | Out-String
        $Host_ = [regex]::Match($d, '"ip"\s*:\s*"([\d\.]+)"').Groups[1].Value
        $tk = [regex]::Match($d, '"token"\s*:\s*"([0-9a-f]+)"').Groups[1].Value
        if ($tk -and -not $Token) { $Token = $tk }
        if ($Host_) { Ok "广播发现 $Host_" }
    }
    if ($Host_) {
        $agArgs = @("--host", $Host_)
        if ($Token) { $agArgs += @("--token", $Token) }
        $r = & python $Agent @agArgs caps 2>&1 | Out-String
        if ($LASTEXITCODE -eq 0 -and $r -match '"level"') {
            $mode = 'A'; Ok "模式 A：C1Pro Key 的 HTTP 接口可达"
        } else {
            Warn "HTTP 不可达（$($r.Substring(0,[Math]::Min(90,$r.Length))))"
            if (Test-Path $AdbExe) {
                & $AdbExe connect "${Host_}:5555" 2>&1 | Out-Null
                & $AdbExe connect "${Host_}:3268" 2>&1 | Out-Null
                & $AdbExe connect "${Host_}:3333" 2>&1 | Out-Null
                $devs = & $AdbExe devices 2>&1 | Out-String
                if ($devs -match '\bdevice\b') { $mode = 'B'; Ok "模式 B：HTTP 不通但 ADB 可用" }
            }
            if ($mode -eq 'C') { Bad "模式 C：HTTP 与 ADB 都不可达" }
        }
    } else {
        Bad "没找到设备 IP。用 -Host_ <IP> 指定（IP 显示在投影仪屏幕顶部大字）"
        $mode = 'C'
    }
} else {
    $mode = if ($Host_) { 'A' } else { 'C' }
    L "-Force：按模式 $mode 执行"
}

# ── 执行还原 ──
function Restore-Pkg([string]$pkg) {
    if ($DryRun) { L "  [dry] 将还原 $pkg"; return }
    if ($mode -eq 'A') {
        $agArgs = @("--host", $Host_)
        if ($Token) { $agArgs += @("--token", $Token) }
        $r = & python $Agent @agArgs enable $pkg 2>&1 | Out-String
        if ($r -match 'OK|now=') { Ok "  已还原 $pkg" } else { Warn "  $pkg 结果不明：$(($r -split "`n" | Select-Object -First 1))" }
    } elseif ($mode -eq 'B') {
        $r = & $AdbExe shell "pm enable $pkg" 2>&1 | Out-String
        if ($r -match 'new state|enabled') { Ok "  已还原 $pkg (adb)" } else { Warn "  $pkg : $($r.Trim())" }
    }
}

if ($pkgs.Count -gt 0 -and $mode -ne 'C') {
    L ""
    L "── 1. 还原被禁用的包（$($pkgs.Count) 个）──"
    foreach ($p in $pkgs) { Restore-Pkg $p }
}

if ($mode -ne 'C') {
    L ""
    L "── 2. 恢复原厂桌面 ──"
    if ($mode -eq 'A') {
        $agArgs = @("--host", $Host_)
        if ($Token) { $agArgs += @("--token", $Token) }
        # 先还原可能被禁的原厂桌面（检查点里若有 launcher/home 字样的包，上面已还原）
        $r = & python $Agent @agArgs home 2>&1 | Out-String
        $cur = [regex]::Match($r, '"currentHome"\s*:\s*"([^"]+)"').Groups[1].Value
        L "  当前 HOME = $cur"
        if ($cur -like 'com.gathin.tvhome*') {
            Warn "  HOME 仍是 cleanyourtv launcher。恢复办法（二选一）："
            Write-Host @"
    ① 投影仪上：长按 launcher 的 Settings 磁贴 → Choose default home → 选原厂桌面
    ② 电脑上拉起系统选择器：
         python agent.py --host $Host_ open home
       然后用遥控器选原厂桌面并勾「始终」
    ③ 若原厂桌面被禁过，先还原它（检查点里应已包含）：
         python agent.py --host $Host_ enable <原厂桌面包名>
"@
        } else {
            Ok "  HOME 已是原厂桌面，无需处理"
        }
    } else {
        $r = & $AdbExe shell "cmd package resolve-activity --brief -a android.intent.action.MAIN -c android.intent.category.HOME" 2>&1 | Out-String
        L "  当前 HOME = $($r.Trim())"
        if ($r -match 'gathin') {
            Warn "  仍是新桌面。用 adb 恢复："
            Write-Host "    $AdbExe shell cmd package set-home-activity --user 0 <原厂桌面>/.MainActivity" -ForegroundColor Yellow
        }
    }

    L ""
    L "── 3. 关掉去广告 Private DNS ──"
    if ($DryRun) { L "  [dry] 将 POST /dns?host=off" }
    elseif ($mode -eq 'A') {
        $agArgs = @("--host", $Host_)
        if ($Token) { $agArgs += @("--token", $Token) }
        $r = & python $Agent @agArgs dns off 2>&1 | Out-String
        if ($r -match 'opportunistic|OK') { Ok "  Private DNS 已恢复自动" } else { Warn "  $($r.Substring(0,[Math]::Min(100,$r.Length)))" }
    } else {
        & $AdbExe shell "settings put global private_dns_mode opportunistic" 2>&1 | Out-Null
        & $AdbExe shell "settings put global private_dns_specifier ''" 2>&1 | Out-Null
        Ok "  已用 adb 恢复 Private DNS"
    }

    if ($Uninstall) {
        L ""
        L "── 4. 卸载我们装的应用（C1Pro Key 自身**永不卸载**）──"
        foreach ($p in @("com.gathin.tvhome", "com.fongmi.android.tv",
                         "com.weekd.miracastreceiver", "io.leancast", "io.github.jqssun.airplay")) {
            if ($DryRun) { L "  [dry] 将卸 $p"; continue }
            if ($mode -eq 'A') {
                $agArgs = @("--host", $Host_)
                if ($Token) { $agArgs += @("--token", $Token) }
                $r = & python $Agent @agArgs uninstall $p 2>&1 | Out-String
                if ($r -match 'REFUSED') { Warn "  $p 被拒绝（自身保护，符合预期）" }
                elseif ($r -match '"ok": true') { Ok "  已卸 $p" }
                else { L "  $p : $(($r -split "`n" | Select-String 'ok|error|not installed' | Select-Object -First 1))" }
            } else {
                $r = & $AdbExe shell "pm uninstall --user 0 $p" 2>&1 | Out-String
                if ($r -match 'Success') { Ok "  已卸 $p (adb)" } else { L "  $p : $($r.Trim())" }
            }
        }
        Warn "  com.c1pro.key 保留（卸了就没有任何远程通道）。要卸请在投影仪设置里手动操作。"
    }
}

# ── 模式 C：极端情况人工救援 ──
if ($mode -eq 'C') {
    Write-Host ""
    Write-Host ("=" * 78) -ForegroundColor Red
    Write-Host "  设备不可达（HTTP 与 ADB 都通不了）—— 人工救援步骤" -ForegroundColor Red
    Write-Host ("=" * 78) -ForegroundColor Red
    Write-Host @"
  先按顺序排除简单原因：
    1) 投影仪是不是待机/关机？按遥控器电源键唤醒，等 60 秒
    2) 是不是换了 IP？看投影仪屏幕顶部大字（C1Pro Key 的界面会显示 IP:端口 和 token）
       若屏幕也黑 → 说明系统层面出问题了，往下走
    3) 路由器是不是隔离了客户端？换手机热点试一次
    4) 是不是精简把 Wi-Fi 或 SystemUI 禁了？
       → 若还能进 C1Pro Key 的界面（屏幕有显示），按遥控器 S 键强制写报告到 U 盘，
         拔 U 盘看 report.json 里的 packages 段，找出被禁的关键包

  如果屏幕全黑 / 卡在开机 logo / 反复重启：
    A. 工厂菜单（不需要 ADB，遥控器操作）
       康佳系常见入口：信源 → 菜单 → 输入 2008（或 1147 / 8899）
       进去后找 FACTORY RESET / 恢复出厂 / SHIPPING INIT
       ⚠️ 注意 Redmi Projector Lite(CVTE) 的记录里，同一菜单下
          SHIPPING INIT 和 BOARD INIT 会**重置整机**，别误按 BOARD INIT
    B. Recovery 恢复出厂（遥控器组合键，各厂商不同）
       常见：断电 → 按住「电源」+「音量-」→ 插电 → 出现 logo 后松开
       进 recovery 后选 wipe data/factory reset
       ⚠️ 会清掉所有用户数据和我们装的应用，但**系统分区不动，能救回来**
    C. 拆机进 RK Maskrom（最后手段，用户已定"先不拆"）
       RK3326 的 Maskrom 是芯片级下载模式，需要：
         · 拆开外壳，找到 eMMC 或短接点（CLK 到 GND）
         · USB-A 转 USB-A 线接 OTG 口（注意：普通 USB-A 对 USB-A 是 host-to-host，
           必须接 RK 的 OTG/device 口，廉价投影仪常常不引出这个口）
         · 用 RKDevTool / upgrade_tool 刷写
       ⚠️ **本机无公开原厂固件**（Reddit r/projectors 已确认），
          所以 Maskrom 也**没有官方镜像可刷** —— 只能刷第三方 RK3326 镜像，
          而投影仪的面板/对焦马达/梯形校正/光源控制是私有 blob，第三方镜像大概率黑屏。
          **这就是"精简必须分批 + 每批重启验证"的原因：这一步走错了没有回头路。**

  预防（下次执行精简前）：
    · 全流程.ps1 默认每批禁完就重启验证，**不要用 -SkipReboot**
    · 先只禁 A 类（AOSP 通用无用包），B/C 类逐个来
    · 原厂桌面**最后才动**，且只在 HOME 交接确认成功后才动
    · 有 su 就先 POST /backup?part=boot 和 system 做全分区备份
"@
    L "模式 C：已打印人工救援步骤"
}

Write-Host ""
L "回滚结束。日志：$Log"

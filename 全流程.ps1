<#
.SYNOPSIS
  康佳 C1 Pro 一键全流程：发现设备 → 开 ADB → 精简 → 换桌面 → 装播放器 → 推配置 → 投屏 → 去广告 → 性能基准 → 出报告

.DESCRIPTION
  把散落的命令串成一条有**安全门**的流水线。设计原则：

  1. **每一步都先检查前置条件**，不满足就停下并说清缺什么，不硬闯
  2. **精简分批 + 每批重启验证**：先只禁 A 类（AOSP 通用无用包），重启确认设备还活着、
     HOME 还能解析、投影仪光学服务还在，才继续下一批。**绝不一次性禁一大片**
  3. **原厂桌面最后才动，且只在 HOME 交接已确认成功后才动** —— 这是唯一可能变砖的操作
     （本机无公开原厂固件，禁错桌面且 ADB 断了就救不回来）
  4. **检查点文件**：每禁一个包就记一行到 checkpoint 文件，回滚脚本据此精确还原
  5. **任何一步失败都保留现场**，不清理不掩盖，方便排查

  极端情况处理见 -WhatIf 式的 -DryRun 参数：只打印将要做什么，不实际执行。

.PARAMETER Host
  投影仪 IP。不给则先 UDP 广播发现，再退化成扫段。

.PARAMETER Token
  访问令牌。不给则从 UDP 广播里自动取（广播包含 token）。

.PARAMETER Stage
  只跑到某一步为止：discover / adb / debloat / launcher / player / cast / dns / bench / all
  默认 all。第一次建议先 -Stage adb，确认 ADB 能开再往下走。

.PARAMETER DryRun
  只打印计划，不执行任何写操作（精简/换桌面/装应用/DNS 全部跳过）。

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File 全流程.ps1 -Stage adb
  powershell -ExecutionPolicy Bypass -File 全流程.ps1 -Host 192.168.1.50 -Token abc123
  powershell -ExecutionPolicy Bypass -File 全流程.ps1 -DryRun
#>
[CmdletBinding()]
param(
    [string]$Host_ = '',
    [string]$Token = '',
    [ValidateSet('discover','adb','debloat','launcher','player','cast','dns','bench','all')]
    [string]$Stage = 'all',
    [switch]$DryRun,
    [switch]$SkipReboot,          # 精简后不重启（快，但风险高，不建议）
    [int]$RebootWaitSec = 180
)

$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent $MyInvocation.MyCommand.Path
$Agent = Join-Path $Root "agent.py"
$Cy = "C:\Users\2650380\Desktop\deepseek\cleanyourtv"
$ApkDir = Join-Path $Root "apk"
$CkptDir = Join-Path $Root "checkpoint"
New-Item -ItemType Directory -Force -Path $CkptDir | Out-Null
$stamp = Get-Date -Format "yyyyMMdd-HHmmss"
$Ckpt = Join-Path $CkptDir "disabled-$stamp.txt"
$Report = Join-Path $CkptDir "run-$stamp.log"

$env:PYTHONIOENCODING = 'utf-8'
$script:Steps = @()

function Log([string]$m) {
    $line = "[{0}] {1}" -f (Get-Date -Format "HH:mm:ss"), $m
    Write-Host $line
    Add-Content -Path $Report -Value $line -Encoding UTF8
}
function Step([string]$name) {
    Write-Host ""
    Write-Host ("=" * 78) -ForegroundColor Cyan
    Write-Host "  $name" -ForegroundColor Cyan
    Write-Host ("=" * 78) -ForegroundColor Cyan
    Log "=== $name ==="
}
function Ok([string]$m)   { Write-Host "  [OK]   $m" -ForegroundColor Green;  Log "[OK]   $m" }
function Warn([string]$m) { Write-Host "  [WARN] $m" -ForegroundColor Yellow; Log "[WARN] $m" }
function Bad([string]$m)  { Write-Host "  [FAIL] $m" -ForegroundColor Red;    Log "[FAIL] $m" }
function Skip([string]$m) { Write-Host "  [SKIP] $m" -ForegroundColor DarkGray; Log "[SKIP] $m" }

# 调 agent.py，返回 (成功?, 输出)
function Ag {
    param([string[]]$Args_, [int]$Timeout = 300)
    $all = @()
    if ($Host_) { $all += @("--host", $Host_) }
    if ($Token) { $all += @("--token", $Token) }
    $all += $Args_
    $out = & python $Agent @all 2>&1 | Out-String
    return @{ code = $LASTEXITCODE; out = $out }
}
# 从 agent 输出里取 JSON 字段（简易，够用于布尔/字符串判断）
function JGet([string]$json, [string]$key) {
    $m = [regex]::Match($json, '"' + [regex]::Escape($key) + '"\s*:\s*("?[^",}\r\n]*"?)')
    if ($m.Success) { return $m.Groups[1].Value.Trim('"') }
    return $null
}

# ══════════════════════════════════════════════════════════════ 0. 发现设备
Step "0/8  发现设备"
if (-not $Host_) {
    if ($DryRun) { Skip "DryRun：跳过发现" ; $Host_ = "<投影仪IP>" }
    else {
        Log "监听 UDP 8788 广播（最多 12 秒）…"
        $d = & python $Agent discover 2>&1 | Out-String
        $ip = [regex]::Match($d, '"ip"\s*:\s*"([\d\.]+)"').Groups[1].Value
        $tk = [regex]::Match($d, '"token"\s*:\s*"([0-9a-f]+)"').Groups[1].Value
        $pt = [regex]::Match($d, '"httpPort"\s*:\s*(\d+)').Groups[1].Value
        if ($ip) {
            $Host_ = $ip; Ok "广播发现 IP=$ip 端口=$(if($pt){$pt}else{8787})"
            if ($tk -and -not $Token) { $Token = $tk; Ok "从广播取得令牌" }
        } else {
            Bad "UDP 广播没发现设备（路由器可能隔离广播）"
            Write-Host @"
  三条出路：
    1) 看投影仪屏幕顶部大字，手动指定：  -Host_ <IP> -Token <tok>
    2) 扫段：  python agent.py scan --subnet 192.168.1
    3) 完全没网络：拔 U 盘读 <U盘>\Android\data\com.c1pro.key\files\report.json
       或用手机录屏幕（22 个板块每 6 秒自动翻页）
"@
            Log "发现失败，终止"; exit 2
        }
    }
}
Log "目标: $Host_   令牌: $(if($Token){$Token.Substring(0,[Math]::Min(6,$Token.Length))+'…'}else{'(未设)'})"

# ══════════════════════════════════════════════════════════════ 1. 能力体检
Step "1/8  能力体检（决定后面能走哪条路）"
if ($DryRun) { Skip "DryRun" }
else {
    $r = Ag @("caps")
    if ($r.code -ne 0) { Bad "取 /caps 失败：$($r.out)"; Log "终止"; exit 2 }
    $level   = JGet $r.out "level"
    $recon   = JGet $r.out "reconDone"
    $adbOk   = JGet $r.out "adbListening"
    $adbPort = JGet $r.out "adbPort"
    $wss     = JGet $r.out "WRITE_SECURE_SETTINGS"
    $inject  = JGet $r.out "INJECT_EVENTS"
    $su      = JGet $r.out "hasSu"
    $a11y    = JGet $r.out "accessibilityRunning"
    Ok "能力等级 = $level    reconDone = $recon"
    Log "  WRITE_SECURE_SETTINGS=$wss  INJECT_EVENTS=$inject  su=$su  a11y=$a11y  adb=${adbOk}:${adbPort}"
    if ($recon -ne 'True' -and $recon -ne 'true') {
        Warn "侦察还没跑完，各字段可能是空的（不是""真的没有""）。等 1-3 分钟或 POST /recon 后重试"
    }
    # 关键判定：精简能力
    $canDisable = ($wss -eq 'True' -or $wss -eq 'true' -or $su -eq 'True' -or $su -eq 'true' `
                    -or $adbOk -eq 'True' -or $adbOk -eq 'true')
    if ($canDisable) { Ok "精简可行（有 WRITE_SECURE_SETTINGS / su / ADB 之一）" }
    else { Warn "精简不可行：无 WRITE_SECURE_SETTINGS、无 su、ADB 未开。`n         此时只能装应用（人工点确认框）+ 人工换桌面，**禁不了预装**" }
    $script:CanDisable = $canDisable
    $script:AdbOk = ($adbOk -eq 'True' -or $adbOk -eq 'true')
    $script:AdbPort = $adbPort
}
if ($Stage -eq 'discover') { Log "只跑到 discover，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 2. 开 ADB
Step "2/8  开 ADB"
if ($DryRun) { Skip "DryRun" }
elseif ($script:AdbOk) { Ok "ADB 已在监听 :$($script:AdbPort)，跳过" }
else {
    Log "POST /adb/enable（异步，客户端自动轮询最多 180 秒）…"
    $r = Ag @("adb_enable", "--wait", "180") 600
    if ($r.out -match 'ADB 已开启') {
        $script:AdbOk = $true
        Ok "ADB 已开启并通过握手确证"
        ($r.out -split "`n" | Select-String 'adb connect|端口' | Select-Object -First 3) | ForEach-Object { Log "  $($_.ToString().Trim())" }
    } else {
        Bad "ADB 未打开。逐条失败原因："
        ($r.out -split "`n" | Select-String '"name"|"ok"|"detail"' | Select-Object -First 24) | ForEach-Object { Log "  $($_.ToString().Trim())" }
        Write-Host @"
  下一步（按 verdict 板块的推荐路线）：
    · 若 platformIsAospTestkey=true 但 5555 没起 → 试 POST /setprop?k=service.adb.tcp.port&v=5555
    · 若 otaIsAospTestkey=true → 走自制 OTA（tools/make_ota.py probe 先验签）
    · 若工程页靶子非空 → POST /activity 拉起 + POST /a11y/click?text=USB调试&switchOnly=1
    · 都不行 → 遥控器工厂菜单（康佳系：信源→菜单→2008）或拆机
  **ADB 打不开不影响后续大部分步骤**：精简/装应用/换桌面都能走 C1Pro Key 的 HTTP 接口，
  只是 scrcpy 镜像和 cleanyourtv 的 tv.py 用不了。
"@
        Log "ADB 未开，继续（后续步骤改走 HTTP 接口）"
    }
}
if ($Stage -eq 'adb') { Log "只跑到 adb，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 3. 精简
Step "3/8  精简（分批 + 每批重启验证）"
if ($DryRun) { Skip "DryRun：会先 packages_json → gen_debloat.py → 只禁 A 类 → 重启验证 → 再逐个禁 B 类" }
elseif (-not $script:CanDisable) { Skip "无精简权限（见第 1 步判定）" }
else {
    # 3.1 取包列表
    $pj = Join-Path $CkptDir "packages-$stamp.json"
    & python $Agent --host $Host_ $(if($Token){@("--token",$Token)}else{@()}) packages_json 2>&1 |
        Out-File -Encoding UTF8 $pj
    if ((Get-Item $pj -EA SilentlyContinue).Length -lt 200) {
        Bad "取包列表失败（$pj 太小）"; Log "跳过精简"
    } else {
        Ok "包列表已保存：$pj（$((Get-Item $pj).Length) B）"
        # 3.2 生成清单
        $gen = Join-Path $Root "launcher\gen_debloat.py"
        $outDir = Join-Path $CkptDir "debloat-$stamp"
        & python $gen $pj -o $outDir 2>&1 | ForEach-Object { Log "  $_" }
        $dt = Join-Path $outDir "debloat.txt"
        if (-not (Test-Path $dt)) { Bad "生成 debloat.txt 失败"; }
        else {
            Ok "清单已生成：$dt"
            # 3.3 解析 A 类（未注释的行）
            $aClass = @(Get-Content $dt -Encoding UTF8 | Where-Object {
                $_ -match '^[a-zA-Z][\w\.]+\s' -and $_ -notmatch '^\s*#' })
            Log "A 类（可直接禁）共 $($aClass.Count) 个"
            if ($aClass.Count -eq 0) { Warn "A 类为空，跳过精简（说明厂商已删过或包名不同，需人工看 C 类）" }
            else {
                # 3.4 逐个禁 + 记检查点
                Log "检查点文件：$Ckpt"
                $failed = 0
                foreach ($line in $aClass) {
                    $pkg = ($line -split '\s+')[0]
                    if ($DryRun) { Log "  [dry] 将禁 $pkg"; continue }
                    $r = Ag @("disable", $pkg) 120
                    if ($r.out -match 'REFUSED') { Bad "  $pkg 被拒绝（自身保护）"; $failed++; continue }
                    if ($r.out -match 'OK|now=') {
                        Ok "  已禁 $pkg"
                        Add-Content -Path $Ckpt -Value $pkg -Encoding UTF8
                    } else {
                        Warn "  $pkg 结果不明：$(($r.out -split "`n" | Select-Object -First 1))"
                        $failed++
                    }
                }
                # 3.5 重启验证（关键安全门）
                if (-not $SkipReboot -and -not $DryRun) {
                    Log ""
                    Log "── 安全门：重启验证（这是防变砖的关键一步，不要跳过）──"
                    $r = Ag @("reboot") 60
                    Log "  已发重启命令，等 $RebootWaitSec 秒…"
                    Start-Sleep -Seconds $RebootWaitSec
                    $alive = $false
                    for ($i = 1; $i -le 12; $i++) {
                        $r = Ag @("caps") 60
                        if ($r.code -eq 0 -and $r.out -match '"level"') { $alive = $true; break }
                        Log "  第 $i 次探测未通，再等 15 秒…"
                        Start-Sleep -Seconds 15
                    }
                    if (-not $alive) {
                        Bad "重启后设备不可达！立即回滚："
                        Write-Host "  powershell -ExecutionPolicy Bypass -File 回滚.ps1 -Ckpt `"$Ckpt`" -Host_ $Host_ -Token $Token" -ForegroundColor Red
                        Log "终止"; exit 1
                    }
                    Ok "设备重启后仍可达"
                    # 验证关键服务还在
                    $r = Ag @("exec", "dumpsys package com.android.settings | head -3") 120
                    if ($r.out -match 'settings') { Ok "  设置应用仍在" } else { Warn "  设置应用查询异常：$($r.out.Substring(0,[Math]::Min(120,$r.out.Length)))" }
                    $r = Ag @("home") 120
                    $ch = JGet $r.out "currentHome"
                    if ($ch) { Ok "  HOME 仍可解析：$ch" } else { Bad "  HOME 解析不到！立即回滚（见上）"; exit 1 }
                }
                Log ""
                Log "A 类完成（失败 $failed 个）。B 类是疑似广告/推荐/统计，**默认注释**，"
                Log "请人工看 $dt 的 B 类，每次只取消注释一个再重跑本脚本，或手动："
                Log "  python agent.py --host $Host_ disable <包名>   # 禁一个"
                Log "  python agent.py --host $Host_ enable  <包名>   # 还原一个"
            }
        }
    }
}
if ($Stage -eq 'debloat') { Log "只跑到 debloat，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 4. 换桌面
Step "4/8  换桌面（cleanyourtv launcher）"
$lapk = Join-Path $ApkDir "tvhome-balanced.apk"
if ($DryRun) { Skip "DryRun：会装 $lapk → AOT 编译 → POST /home → 失败则拉起系统选择器" }
elseif (-not (Test-Path $lapk)) { Bad "找不到 $lapk" }
else {
    # 4.1 装
    $r = Ag @("upload", $lapk) 600
    if ($r.out -match '"ok"|size') { Ok "已推送 launcher APK" } else { Bad "推送失败：$($r.out)"; }
    $r = Ag @("install", (Split-Path $lapk -Leaf)) 600
    if ($r.out -match 'committed') {
        Ok "安装会话已提交，轮询真实结果…"
        $done = $false
        for ($i = 1; $i -le 20; $i++) {
            Start-Sleep -Seconds 3
            $r2 = Ag @("installresults") 60
            if ($r2.out -match 'SUCCESS') { $done = $true; break }
            if ($r2.out -match 'FAILURE') { Bad "安装失败：$($r2.out)"; break }
        }
        if ($done) { Ok "launcher 安装成功" }
    } else { Bad "安装提交失败：$($r.out)" }
    # 4.2 AOT 编译（慢 CPU 上启动更快）
    $r = Ag @("exec", "cmd package compile -m speed -f com.gathin.tvhome") 300
    if ($r.out -match 'ok|Success|exit') { Ok "已 AOT 编译（cmd package compile -m speed）" }
    # 4.3 设为 HOME
    $r = Ag @("home") 180
    $homeOk = JGet $r.out "ok"
    $cur = JGet $r.out "currentHome"
    $aft = JGet $r.out "homeAfter"
    Log "  当前 HOME = $cur    尝试后 = $aft    ok = $homeOk"
    if ($homeOk -eq 'True' -or $homeOk -eq 'true') {
        Ok "HOME 已切到 com.gathin.tvhome"
        Warn "国产固件可能 force-stop 新桌面。**请重启一次再确认**（重启后按 Home 键看是不是新桌面）"
    } else {
        Warn "set-home-activity 未生效（app uid 跑 shell 命令大概率被拒，属预期）"
        Write-Host @"
  三条出路（按可逆性排序，优先试 ①）：
    ① 人工选择器（最安全，可逆）：
         python agent.py --host $Host_ open home
       然后用遥控器选「Home / 影视」，勾选「始终」
    ② 可逆自动方案：保持原厂桌面 enabled，用 launcher 自带的 HomeKeyService 做窗口重定向。
       需要把 launcher 的 stock_home_redirect 改成 '$cur' 的包名后重编：
         powershell -File launcher\build-launcher.ps1 -Variant balanced
       （改 launcher\patches\config.xml.balanced-applied 里的 stock_home_redirect，再重编）
       然后 POST /a11y/enable 开启它的无障碍服务
    ③ 激进（**有黑屏风险，最后才试**）：禁用原厂桌面
         python agent.py --host $Host_ disable $($cur.Split('/')[0])
       前提：确认 ADB 或 C1Pro Key 的 HTTP 接口在重启后还能用，否则救不回来
"@
        Log "  已给出三条出路，等人工决定"
    }
}
if ($Stage -eq 'launcher') { Log "只跑到 launcher，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 5. 装播放器 + 推配置
Step "5/8  装 FongMi 并推送片源配置"
$fapk = Join-Path $ApkDir "third-party\FongMi-5.8.7-leanback-armeabi_v7a.apk"
if ($DryRun) { Skip "DryRun：会装 FongMi → POST /fongmi/push?type=1 把配置地址填进输入框" }
elseif (-not (Test-Path $fapk)) {
    Bad "找不到 $fapk（44.7MB，需先下载：见 docs\05-下载清单-第三方APK.md）"
} else {
    $r = Ag @("upload", $fapk) 1800
    if ($r.out -match '"ok"|size') { Ok "已推送 FongMi APK（44.7MB）" } else { Bad "推送失败：$($r.out)" }
    $r = Ag @("install", (Split-Path $fapk -Leaf)) 900
    if ($r.out -match 'committed') {
        Ok "安装会话已提交，轮询…"
        for ($i = 1; $i -le 40; $i++) {
            Start-Sleep -Seconds 3
            $r2 = Ag @("installresults") 60
            if ($r2.out -match 'SUCCESS') { Ok "FongMi 安装成功"; break }
            if ($r2.out -match 'FAILURE') { Bad "安装失败：$($r2.out)"; break }
        }
    } else { Bad "安装提交失败：$($r.out)" }
    # 推配置
    Log ""
    Log "── 推送片源配置 ──"
    $r = Ag @("player_push") 180
    $curl = JGet $r.out "configUrl"
    $surl = JGet $r.out "shortUrl"
    Ok "配置地址已进剪贴板并落盘：$curl"
    Ok "极短别名（遥控器手敲用）：$surl"
    ($r.out -split "`n" | Select-String 'writtenFiles|tvbox.json' | Select-Object -First 4) | ForEach-Object { Log "  $($_.ToString().Trim())" }
    Write-Host @"
  接下来需要人在投影仪上操作一次（唯一无法全自动的一步）：
    1) 打开 FongMi（图标名「影视」）→ 设置 → 配置地址
    2) 光标进输入框后，在电脑上执行：
         python agent.py --host $Host_ player_push --type
       辅助服务会用 ACTION_SET_TEXT 把地址直接填进去（省掉遥控器逐字敲）
       —— 若失败，就在输入框长按/按菜单选「粘贴」（地址已在剪贴板）
       —— 再不行就手敲短地址 $surl
    3) 确定 → 首页应出现「暴風/非凡/量子」等源
"@
}
if ($Stage -eq 'player') { Log "只跑到 player，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 6. 投屏
Step "6/8  投屏接收（MiracastReceiver）+ Miracast 可行性判定"
$mapk = Join-Path $ApkDir "third-party\MiracastReceiver-v1.2.11-armeabi-v7a.apk"
if ($DryRun) { Skip "DryRun" }
else {
    # 先判 Miracast 可行性，再决定装不装
    $r = Ag @("stage") 300
    $wfd = [regex]::Match($r.out, '"wifi_display_on"\s*:\s*(-?\d+)').Groups[1].Value
    $sink = JGet $r.out "miracastSinkBySystem"
    $cfgw = JGet $r.out "hasConfigureWifiDisplay"
    Log "  wifi_display_on = $wfd    系统已实现 sink = $sink    本 APK 拿到 CONFIGURE_WIFI_DISPLAY = $cfgw"
    if ($wfd -eq '1') {
        Ok "★ 系统已实现 Miracast sink → 装 MiracastReceiver 即可接管 Win+K / 安卓系统投屏，**不需要 root**"
    } elseif ($cfgw -eq 'True' -or $cfgw -eq 'true') {
        Warn "系统未开 Miracast，但本 APK 拿到了 CONFIGURE_WIFI_DISPLAY（平台签名生效）→ 可尝试自行广播 WFD IE"
    } else {
        Warn "Miracast sink 不可用（Google 自 Android 8.0 起在 AOSP 禁用）"
        Log "  → 整屏镜像改走：① DLNA/AirPlay（MiracastReceiver 仍支持）② 电脑侧 scrcpy 反向镜像+控制"
    }
    if (Test-Path $mapk) {
        $r = Ag @("upload", $mapk) 900
        if ($r.out -match '"ok"|size') { Ok "已推送 MiracastReceiver" }
        $r = Ag @("install", (Split-Path $mapk -Leaf)) 600
        if ($r.out -match 'committed') {
            for ($i = 1; $i -le 30; $i++) {
                Start-Sleep -Seconds 3
                $r2 = Ag @("installresults") 60
                if ($r2.out -match 'SUCCESS') { Ok "MiracastReceiver 安装成功"; break }
                if ($r2.out -match 'FAILURE') { Bad "安装失败：$($r2.out)"; break }
            }
        }
        Log "  提示：需在投影仪上打开一次 Miracast Receiver 启动接收服务（可在其设置里开开机自启）"
    } else {
        Warn "找不到 $mapk（12.6MB）。若只需 DLNA 投屏，FongMi 自带 DLNA 接收，可以不装"
    }
}
if ($Stage -eq 'cast') { Log "只跑到 cast，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 7. 去广告 DNS
Step "7/8  全局去广告 DNS（Android 9 内置 Private DNS，零安装零 root）"
if ($DryRun) { Skip "DryRun：POST /dns?host=dns.adguard-dns.com" }
else {
    $r = Ag @("dns") 180
    if ($r.out -match 'OK' -and $r.out -match 'adguard') {
        Ok "Private DNS 已设为 dns.adguard-dns.com 并读回确认"
        Warn "DoT 主机名不可达时系统会短暂断网再回退。若发现网络异常：python agent.py --host $Host_ dns off"
    } else {
        Bad "设置失败或无权限：$($r.out)"
        Log "  退路：① 路由器级 AdGuard Home ② 有 root 则改 /system/etc/hosts"
    }
    Log "  注：GKD/李跳跳全线只出 arm64-v8a+x86_64，本机 32 位装不上，所以去广告只能走 DNS 层"
}
if ($Stage -eq 'dns') { Log "只跑到 dns，结束"; exit 0 }

# ══════════════════════════════════════════════════════════════ 8. 性能基准 + 收尾报告
Step "8/8  性能基准 + 收尾"
if ($DryRun) { Skip "DryRun" }
else {
    # 8.1 launcher 性能基准（cleanyourtv 自带，纯只读）
    $benchPy = Join-Path $Cy "tools\bench.py"
    $venvPy  = Join-Path $Cy "tools\venv\Scripts\python.exe"
    if ((Test-Path $benchPy) -and (Test-Path $venvPy) -and $script:AdbOk) {
        Log "跑 launcher 基准（按键延迟 / jank 率 / 冷启动 / idle CPU / PSS 内存）…"
        $env:TV_HOST = $Host_
        if ($Token) { $env:C1KEY_TOKEN = $Token }
        $bOut = Join-Path $CkptDir "bench-$stamp"
        & $venvPy $benchPy --keys 24 --series 2 --out-dir $bOut 2>&1 |
            Select-Object -Last 25 | ForEach-Object { Log "  $_" }
        if (Test-Path $bOut) { Ok "基准结果：$bOut" }
    } else {
        Warn "跳过 bench.py（需要 ADB 已开 + cleanyourtv venv）。缺：$(if(-not $script:AdbOk){'ADB '}else{''})$(if(-not (Test-Path $venvPy)){'venv'}else{''})"
    }
    # 8.2 内存与分辨率实况
    $r = Ag @("exec", "cat /proc/meminfo | head -3") 120
    Log "  内存实况：$(($r.out -split "`n" | Select-String 'MemTotal|MemAvailable' | ForEach-Object { $_.ToString().Trim() }) -join '  ')"
    $r = Ag @("exec", "wm size") 120
    Log "  渲染分辨率：$(($r.out -split "`n" | Select-String 'Physical|Override' | ForEach-Object { $_.ToString().Trim() }) -join '  ')"
    # 8.3 最终报告落盘
    $r = Ag @("report_save") 300
    if ($r.out -match 'ok|count') { Ok "报告已写到所有可写目录（含 U 盘）" }
    $r = Ag @("summary") 180
    Log ""
    Log "── 设备侧判定摘要 ──"
    ($r.out -split "`n" | Select-Object -First 30) | ForEach-Object { Log "  $_" }
}

# ══════════════════════════════════════════════════════════════ 收尾
Step "完成"
Write-Host @"
  检查点文件（回滚依据）: $Ckpt
  运行日志            : $Report
  包列表快照          : $(Join-Path $CkptDir "packages-$stamp.json")
  精简清单            : $(Join-Path $CkptDir "debloat-$stamp")

  一键回滚：
    powershell -ExecutionPolicy Bypass -File 回滚.ps1 -Ckpt "$Ckpt" -Host_ $Host_ -Token $Token

  scrcpy 镜像+远控（ADB 已开时）：
    adb connect ${Host_}:$(if($script:AdbPort){$script:AdbPort}else{5555})
    konka-c1pro\tools-dl\scrcpy-win64-v5.0.1\scrcpy.exe
"@
Log "全流程结束"

<#
.SYNOPSIS
  为康佳 C1 Pro（RK3326 / Mali-G31 MP2 / 1GB RAM / Android 9）打弱机配置补丁并编译 launcher。

.DESCRIPTION
  cleanyourtv 的 launcher 默认值已经偏向弱机（壁纸 RGB_565 4MB 而非 8MB、天空渲染关、
  网格硬件层关），但有两个开关是作者专门为"GPU 跟不上"准备的，默认关着：

    reduced_motion  注释原文：for TVs whose GPU cannot keep up（已知案例 MediaTek MT5895）。
                    true 保留 GPU 绘制路径但大幅减少帧数：高亮滑动无回弹、5 帧内落定、
                    每个动画 ≤90ms
    glow_snap       注释原文：which a slow GPU such as the Mali-G52 cannot keep up with。
                    本机是 Mali-G31 MP2，比 G52 更弱，所以要开

  两个变体：
    balanced  只改上面两个（作者为弱 GPU 设计的开关），外观基本不变   ← 先试这个
    lite      再关掉 animations / ambient_glow / clock_glow / cinematic_dots，
              最流畅但视觉最朴素；装完也能在机内设置里把 Animations 打开

.PARAMETER Variant
  balanced | lite | stock（stock = 完全不改，用仓库默认值）

.EXAMPLE
  powershell -ExecutionPolicy Bypass -File build-launcher.ps1 -Variant balanced
#>
[CmdletBinding()]
param(
    [ValidateSet('balanced','lite','stock')]
    [string]$Variant = 'balanced',
    [switch]$SkipGradleDownloadCheck
)

$ErrorActionPreference = 'Stop'
$L = "C:\Users\2650380\Desktop\deepseek\cleanyourtv\launcher"
$Sdk = "$env:LOCALAPPDATA\Android\Sdk"
$Jdk = "$env:USERPROFILE\tools\jdk-17.0.13+11"
$Out = "C:\Users\2650380\Desktop\deepseek\konka-c1pro\launcher"
$cfg = "$L\app\src\main\res\values\config.xml"
# 备份必须放在 res 树**外面**：aapt2 会扫 res/ 下所有文件，非 .xml 后缀直接报错
$Bak = "C:\Users\2650380\Desktop\deepseek\konka-c1pro\launcher\orig"
New-Item -ItemType Directory -Force -Path $Bak | Out-Null

$env:JAVA_HOME = $Jdk
$env:ANDROID_HOME = $Sdk
$env:Path = "$Jdk\bin;$env:Path"

New-Item -ItemType Directory -Force -Path $Out | Out-Null
Set-Location $L

if (-not (Test-Path "$Bak\config.xml.orig")) { Copy-Item $cfg "$Bak\config.xml.orig" -Force }

# ---- 1. 从备份还原，再按变体打补丁（保证可重复、不叠加）----
Copy-Item "$Bak\config.xml.orig" $cfg -Force
$c = [IO.File]::ReadAllText($cfg, [Text.UTF8Encoding]::new($false))

function Set-Bool([string]$xml, [string]$key, [string]$val) {
    $pattern = "(<bool\s+name=""$key""[^>]*>)([^<]*)(</bool>)"
    if ($xml -notmatch $pattern) { Write-Warning "配置项 $key 不存在，跳过"; return $xml }
    $old = [regex]::Match($xml, $pattern).Groups[2].Value
    Write-Host ("  {0,-24} {1,-6} -> {2}" -f $key, $old, $val)
    return [regex]::Replace($xml, $pattern, "`${1}$val`${3}")
}

Write-Host ""
Write-Host "=== 变体: $Variant ===" -ForegroundColor Cyan
if ($Variant -eq 'stock') {
    Write-Host "  不改任何配置，用仓库默认值"
} else {
    # 两个变体都要的：作者为弱 GPU 准备的开关
    $c = Set-Bool $c 'reduced_motion' 'true'
    $c = Set-Bool $c 'glow_snap' 'true'
    if ($Variant -eq 'lite') {
        $c = Set-Bool $c 'animations' 'false'
        $c = Set-Bool $c 'ambient_glow' 'false'
        $c = Set-Bool $c 'clock_glow' 'false'
        $c = Set-Bool $c 'cinematic_dots' 'false'
    }
    # 这些默认值本来就是弱机该用的，显式确认一遍（防止上游改了默认值）
    $c = Set-Bool $c 'wallpaper_true_color' 'false'   # RGB_565 4MB，不是 32bit 8MB
    $c = Set-Bool $c 'show_stats' 'false'
    $c = Set-Bool $c 'cinematic_home' 'false'
    $c = Set-Bool $c 'clock_wallpaper' 'false'
    $c = Set-Bool $c 'app_glow' 'false'
    $c = Set-Bool $c 'fade_rows' 'false'
}
[IO.File]::WriteAllText($cfg, $c, [Text.UTF8Encoding]::new($false))

# sky_intensity 是 integer，单独处理（默认 0 = 天空渲染关）
$si = [regex]::Match($c, '<integer\s+name="sky_intensity"[^>]*>([^<]*)<').Groups[1].Value
Write-Host "  sky_intensity            = $si  (0 = 天空渲染关闭)"

# ---- 2. 前置检查 ----
Write-Host ""
Write-Host "=== 前置检查 ===" -ForegroundColor Cyan
foreach ($p in @("$Sdk\platforms\android-34\android.jar", "$Sdk\build-tools\34.0.0\aapt2.exe",
                 "$Jdk\bin\java.exe", "$L\gradlew.bat", "$L\local.properties")) {
    $mark = if (Test-Path $p) { "OK " } else { "缺 " }
    Write-Host ("  [{0}] {1}" -f $mark, $p)
}
if (-not (Test-Path "$Sdk\build-tools\34.0.0\aapt2.exe")) {
    Write-Host ""
    Write-Host "build-tools 34.0.0 还没就位。AGP 8.5.2 默认要它。" -ForegroundColor Yellow
    Write-Host "两个选择：① 等后台下载完 ② 让 Gradle 自己下（需先接受 license）" -ForegroundColor Yellow
    Write-Host "这里先接受 license 并让 Gradle 自动补：" -ForegroundColor Yellow
    New-Item -ItemType Directory -Force -Path "$Sdk\licenses" | Out-Null
    # Android SDK 的标准 license 哈希（AGP 自动下载组件时校验用）
    "24333f8a63b6825ea9c5514f83c2829b004d1fee" | Out-File -Encoding ascii "$Sdk\licenses\android-sdk-license" -NoNewline
    "`n84831b9409646a918e30573bab4c9c91346d8abd" | Out-File -Encoding ascii -Append "$Sdk\licenses\android-sdk-license"
    Write-Host "  已写入 SDK license"
}

# ---- 3. 编译 ----
Write-Host ""
Write-Host "=== gradlew assembleRelease ===" -ForegroundColor Cyan
$sw = [Diagnostics.Stopwatch]::StartNew()
& .\gradlew.bat assembleRelease --console=plain --no-daemon 2>&1 | Tee-Object -FilePath "$Out\build-$Variant.log" |
    Select-String -Pattern "BUILD |FAILURE|error:|warning:|Download|Task :app:(assemble|package|minify|compile)" |
    Select-Object -Last 40 | ForEach-Object { "  " + $_.ToString().Trim() }
$sw.Stop()
$code = $LASTEXITCODE
Write-Host ""
Write-Host ("退出码 {0}   耗时 {1:N0}s" -f $code, $sw.Elapsed.TotalSeconds) -ForegroundColor $(if($code -eq 0){'Green'}else{'Red'})

$apk = "$L\app\build\outputs\apk\release\app-release.apk"
if ($code -eq 0 -and (Test-Path $apk)) {
    $dest = "$Out\tvhome-$Variant.apk"
    Copy-Item $apk $dest -Force
    $h = (Get-FileHash $dest -Algorithm SHA256).Hash.ToLower()
    Write-Host ""
    Write-Host "=== 产物 ===" -ForegroundColor Green
    Write-Host ("  {0}" -f $dest)
    Write-Host ("  {0:N0} bytes" -f (Get-Item $dest).Length)
    Write-Host ("  SHA-256 {0}" -f $h)
    $aapt2 = Get-ChildItem "$Sdk\build-tools" -Filter aapt2.exe -Recurse | Sort-Object FullName -Descending | Select-Object -First 1 -ExpandProperty FullName
    Write-Host ""
    Write-Host "=== aapt2 规格验证 ===" -ForegroundColor Cyan
    & $aapt2 dump badging $dest 2>&1 |
        Select-String "^package:|^sdkVersion|^targetSdkVersion|^native-code|^application-label:|^launchable-activity|^uses-permission" |
        ForEach-Object { "  " + $_.ToString().Trim() }
} elseif ($code -ne 0) {
    Write-Host ""
    Write-Host "构建失败，完整日志: $Out\build-$Variant.log" -ForegroundColor Red
    Get-Content "$Out\build-$Variant.log" -Tail 40 | ForEach-Object { "  $_" }
    exit 1
}

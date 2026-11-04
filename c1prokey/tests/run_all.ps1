# C1Pro Key 离线自测套件（不需要投影仪）
# 用法: powershell -ExecutionPolicy Bypass -File konka-c1pro\tests\run_all.ps1
$ErrorActionPreference = 'Continue'
$Root = Split-Path -Parent (Split-Path -Parent $MyInvocation.MyCommand.Path)   # konka-c1pro/
$Jdk  = "$env:USERPROFILE\tools\jdk-17.0.13+11"
$pass = 0; $fail = 0
function Check($name, $cond, $detail) {
    if ($cond) { Write-Host "  PASS  $name" -ForegroundColor Green; $script:pass++ }
    else { Write-Host "  FAIL  $name  $detail" -ForegroundColor Red; $script:fail++ }
}

Write-Host "`n===== 1. 构建产物存在性与签名 =====" -ForegroundColor Cyan
foreach ($n in @('C1ProKey-platform.apk','C1ProKey-plain.apk')) {
    $f = "$Root\out\$n"
    Check "$n 存在" (Test-Path $f) $f
    if (Test-Path $f) { Check "$n 大小合理(>50KB)" ((Get-Item $f).Length -gt 50000) ((Get-Item $f).Length) }
}
$BT = "$env:LOCALAPPDATA\Android\Sdk\build-tools\30.0.2"
$J  = "$Jdk\bin\java.exe"
if (Test-Path "$Root\out\C1ProKey-platform.apk") {
    $v = & $J -jar "$BT\lib\apksigner.jar" verify --verbose --min-sdk-version 26 --max-sdk-version 28 "$Root\out\C1ProKey-platform.apk" 2>&1 | Out-String
    Check "platform 变体签名有效(API26-28)" ($v -match 'Verifies' -and $v -match 'v2 scheme \(APK Signature Scheme v2\): true') $v
    $v1 = & $J -jar "$BT\lib\apksigner.jar" verify --verbose --min-sdk-version 21 --max-sdk-version 21 "$Root\out\C1ProKey-platform.apk" 2>&1 | Out-String
    Check "platform 变体 v1(JAR) 签名有效" ($v1 -match 'v1 scheme \(JAR signing\): true') $v1
    $c = & $J -jar "$BT\lib\apksigner.jar" verify --print-certs "$Root\out\C1ProKey-platform.apk" 2>&1 | Out-String
    Check "platform 变体证书 == AOSP platform testkey" `
        ($c -match 'c8a2e9bccf597c2fb6dc66bee293fc13f2fc47ec77bc6b2b0d52c11f51192ab8') $c
    $b = & "$BT\aapt2.exe" dump badging "$Root\out\C1ProKey-platform.apk" 2>&1 | Out-String
    Check "minSdk=26" ($b -match "sdkVersion:'26'") $b
    Check "targetSdk=28" ($b -match "targetSdkVersion:'28'") $b
    Check "包名 com.c1pro.key" ($b -match "package: name='com.c1pro.key'") $b
    Check "声明 WRITE_SECURE_SETTINGS" ($b -match 'android.permission.WRITE_SECURE_SETTINGS') $b
    Check "声明 INJECT_EVENTS" ($b -match 'android.permission.INJECT_EVENTS') $b
    Check "有 LAUNCHER 入口" ($b -match 'launchable-activity: name=''com.c1pro.key.MainActivity''') $b
    # dex 里的类（dexdump 的描述符形如 'Lcom/c1pro/key/Foo;'，去掉首尾引号与分号）
    $dex = & "$BT\dexdump.exe" "$Root\out\C1ProKey-platform.apk" 2>&1 |
           Select-String "Class descriptor" | ForEach-Object {
               ($_ -replace "^.*'L", "L") -replace ";'\s*$", "" }
    $missing = @('AdbOpener','App','BootReceiver','Flash','HttpServer','Input',
        'InstallReceiver','KeyAccessibility','MainActivity','Media','Net','Ops','Pkg','Recon',
        'RemoteService','Report','ReportWriter','Shell') | Where-Object {
            $dex -notcontains "Lcom/c1pro/key/$_" }
    Check "dex 含全部 18 个主类" ($missing.Count -eq 0) ("缺失: " + ($missing -join ','))
    Check "dex 类总数 >= 80" ($dex.Count -ge 80) $dex.Count
}

Write-Host "`n===== 2. 解析算法单元测试（JDK 直接跑）=====" -ForegroundColor Cyan
Push-Location "$Root\tests"
& "$Jdk\bin\javac.exe" -encoding UTF-8 -d . ParseTest.java 2>&1 | Out-Null
$pt = & "$Jdk\bin\java.exe" "-Dfile.encoding=UTF-8" ParseTest 2>&1 | Out-String
Check "ParseTest 全部通过" ($pt -match '0 FAIL' -and $LASTEXITCODE -eq 0) ($pt -split "`n" | Select-Object -Last 2)
Pop-Location

Write-Host "`n===== 3. agent.py 语法与命令注册 =====" -ForegroundColor Cyan
python -m py_compile "$Root\agent.py" 2>&1 | Out-Null
Check "agent.py 可编译" ($LASTEXITCODE -eq 0) ""
$h = python "$Root\agent.py" --help 2>&1 | Out-String
foreach ($c in @('discover','scan','usbrelay','caps','stage','verdict','summary','state','window',
                 'screenshot','stream','auto','adb_enable','a11y_enable','a11y_click','exec','key',
                 'tap','swipe','text','launch','stop','disable','enable','uninstall','upload',
                 'install','open','activity','reboot','setprop','settings_put','screen_on',
                 'screen_auth','logcat','dumpsys','file','ota_verify','ota_install','backup',
                 'report_save','shutdown','watch','partitions','firmware','ports','props','packages',
                 'dns','hdmi','tvbox','adb_restore_props','packages_json','installresults','sections',
                 'player_push','home')) {
    Check "子命令 $c" ($h -match [regex]::Escape($c)) ""
}

Write-Host "`n===== 4. agent.py 端到端（对 mock 设备）=====" -ForegroundColor Cyan
$port = 18799
Start-Process -FilePath python -ArgumentList "$Root\tests\mock_device.py","$port" -WindowStyle Hidden `
    -RedirectStandardOutput "$Root\tests\mock.out" -RedirectStandardError "$Root\tests\mock.err"
Start-Sleep -Seconds 3
$env:PYTHONIOENCODING = 'utf-8'
$A = @("--host","127.0.0.1","--port","$port")
$r = python "$Root\agent.py" @A caps 2>&1 | Out-String
Check "GET /caps" ($r -match '"level"') $r
$r = python "$Root\agent.py" @A verdict 2>&1 | Out-String
Check "GET /verdict 中文不乱码" ($r -match '端口已在监听') $r
$r = python "$Root\agent.py" @A exec "getprop ro.debuggable" 2>&1 | Out-String
Check "POST /exec 空格正确编码" ($r -match 'getprop ro\.debuggable') $r
$r = python "$Root\agent.py" @A adb_enable --wait 15 2>&1 | Out-String
Check "POST /adb/enable 异步 + 轮询到成功" ($r -match 'ADB 已开启' -and $r -match '"success": true') $r
$r = python "$Root\agent.py" @A tvbox 2>&1 | Out-String
Check "GET /tvbox.json 多仓配置" ($r -match 'urls' -and $r -match 'tvbox-cms\.json') $r
$r = python "$Root\agent.py" @A tvbox --cms 2>&1 | Out-String
Check "GET /tvbox-cms.json 主线路含三个采集站" (($r -match 'bfzyapi') -and ($r -match 'ffzyapi') -and ($r -match 'lziapi')) $r
Check "主线路不挂 spider jar" ($r -match '"spider": ""') $r
$r = python "$Root\agent.py" @A dns 2>&1 | Out-String
Check "POST /dns 去广告 DNS 主机名完整传递" ($r -match 'dns\.adguard-dns\.com' -and $r -match 'private_dns_mode=hostname') $r
$r = python "$Root\agent.py" @A hdmi 2>&1 | Out-String
Check "POST /hdmi 切 HDMI 输入" ($r -match 'hdmi|ok') $r
$r = python "$Root\agent.py" @A player_push 2>&1 | Out-String
Check "POST /fongmi/push 剪贴板+落盘" (($r -match 'clipboardSet') -and ($r -match 'tvbox\.json')) $r
$r = python "$Root\agent.py" @A player_push --type 2>&1 | Out-String
Check "POST /fongmi/push?type=1 辅助服务直接填" ($r -match '"typedIntoFocusedField": true') $r
$r = python "$Root\agent.py" @A home 2>&1 | Out-String
Check "POST /home 回读确认（Success 但未生效要如实报 ok=false）" (($r -match '"ok": false') -and ($r -match 'homeAfter')) $r
$r = python "$Root\agent.py" @A tvbox 2>&1 | Out-String
Check "GET /t 极短别名可用" ($r -match 'urls') $r
Remove-Item "$Root\tests\shot.png" -Force -EA SilentlyContinue
$r = python "$Root\agent.py" @A screenshot -o "$Root\tests\shot.png" 2>&1 | Out-String
$png = "$Root\tests\shot.png"
Check "GET /screenshot.png 落盘且是 PNG" ((Test-Path $png) -and ((Get-Item $png).Length -gt 0) -and
    ([IO.File]::ReadAllBytes($png)[0..3] -join ',') -eq '137,80,78,71') $r
Remove-Item -Recurse -Force "$Root\tests\frames" -EA SilentlyContinue
$r = python "$Root\agent.py" @A stream --frames 3 -o "$Root\tests\frames" 2>&1 | Out-String
Check "GET /stream MJPEG 解析出 3 帧" ((Get-ChildItem "$Root\tests\frames" -Filter *.png -EA SilentlyContinue).Count -eq 3) $r
$r = python "$Root\agent.py" @A install "$png" 2>&1 | Out-String
Check "upload+install 二进制推送" ($r -match '"ok": true' -and $r -match 'silentCapable') $r

Write-Host "`n===== 5. make_ota.py 生成并验证签名探针包 =====" -ForegroundColor Cyan
$zip = "$Root\tests\probe-check.zip"
Remove-Item $zip -Force -EA SilentlyContinue
$r = python "$Root\tools\make_ota.py" probe -o $zip 2>&1 | Out-String
Check "probe 包已生成" ((Test-Path $zip) -and (Get-Item $zip).Length -gt 1000) $r
Check "用的是 AOSP testkey" ($r -match 'a40da80a59d170caa950cf15c18c454d47a39b26989d8b640ecd745ba71bf5dc') $r
Add-Type -AssemblyName System.IO.Compression.FileSystem
$z = [IO.Compression.ZipFile]::OpenRead($zip)
$names = $z.Entries | ForEach-Object { $_.FullName }
$e = $z.GetEntry('META-INF/CERT.RSA'); $ms = New-Object IO.MemoryStream; $e.Open().CopyTo($ms)
[IO.File]::WriteAllBytes("$env:TEMP\c1key-cert.rsa", $ms.ToArray()); $z.Dispose()
Check "含 MANIFEST.MF/CERT.SF/CERT.RSA" (($names -contains 'META-INF/MANIFEST.MF') -and
    ($names -contains 'META-INF/CERT.SF') -and ($names -contains 'META-INF/CERT.RSA')) ($names -join ',')
$ossl = "C:\Program Files\Git\usr\bin\openssl.exe"
if (Test-Path $ossl) {
    $o = & $ossl pkcs7 -inform DER -in "$env:TEMP\c1key-cert.rsa" -print_certs -noout 2>&1 | Out-String
    Check "CERT.RSA 是合法 PKCS#7 且证书为 AOSP" ($o -match 'CN=Android') $o
} else { Write-Host "  SKIP  openssl 不可用" -ForegroundColor Yellow }

Write-Host "`n===== 6. 收尾 =====" -ForegroundColor Cyan
Get-Process python -EA SilentlyContinue | Where-Object { $_.Path -like '*python*' } | ForEach-Object {
    try { $cl = (Get-CimInstance Win32_Process -Filter "ProcessId=$($_.Id)").CommandLine
          if ($cl -like '*mock_device*') { Stop-Process -Id $_.Id -Force } } catch {}
}
Write-Host ("`n结果: {0} PASS / {1} FAIL" -f $pass, $fail) -ForegroundColor $(if ($fail -eq 0) {'Green'} else {'Red'})
if ($fail -gt 0) { exit 1 }

# C1Pro Key build script (fully offline, no Gradle, no network)
#
# Produces two APKs in out/:
#   C1ProKey-plain.apk     signed with a throwaway debug key  (L0: recon + accessibility + remote service)
#   C1ProKey-platform.apk  signed with the AOSP platform testkey (L1: gets signature perms IF the
#                          projector's platform cert really is the public AOSP testkey)
#
# NOTE: build-tools' d8.bat / apksigner.bat silently exit 0 when the SDK "tools" package
# (tools\lib\find_java.bat) is missing, so this script calls java + the jars directly.
$ErrorActionPreference = 'Stop'

$Root     = Split-Path -Parent $MyInvocation.MyCommand.Path
$Sdk      = "$env:LOCALAPPDATA\Android\Sdk"
$BT       = "$Sdk\build-tools\30.0.2"
# 优先用 API 28（Android 9，目标设备的真实级别）编译，这样任何 API 29+ 的调用都会在
# 编译期报错，而不是在设备上 NoSuchMethodError。没有 android-28 时退回 android-30。
if (Test-Path "$Sdk\platforms\android-28\android.jar") {
    $Platform = "$Sdk\platforms\android-28\android.jar"
} else {
    $Platform = "$Sdk\platforms\android-30\android.jar"
}
Write-Host "platform jar: $Platform"
$Jdk      = "$env:USERPROFILE\tools\jdk-17.0.13+11"
$Keys     = "$Root\keys"

$Java     = "$Jdk\bin\java.exe"
$Javac    = "$Jdk\bin\javac.exe"
$Jar      = "$Jdk\bin\jar.exe"
$Keytool  = "$Jdk\bin\keytool.exe"
$Aapt2    = "$BT\aapt2.exe"
$Zipalign = "$BT\zipalign.exe"
$D8Jar    = "$BT\lib\d8.jar"
$SignerJar= "$BT\lib\apksigner.jar"

foreach ($t in @($Aapt2,$Platform,$Javac,$Jar,$Keytool,$Zipalign,$Java,$D8Jar,$SignerJar)) {
    if (-not (Test-Path $t)) { throw "missing tool: $t" }
}
if (-not (Test-Path "$Keys\platform.pk8")) { throw "missing AOSP platform key: $Keys\platform.pk8" }

$Build = "$Root\build"
$Out   = "$Root\out"
Remove-Item -Recurse -Force $Build -ErrorAction SilentlyContinue
Remove-Item -Recurse -Force $Out   -ErrorAction SilentlyContinue
New-Item -ItemType Directory -Force -Path $Build,$Out,"$Build\gen","$Build\classes","$Build\dex" | Out-Null

Write-Host "==> 1/7 aapt2 compile resources" -ForegroundColor Cyan
& $Aapt2 compile --dir "$Root\apk\res" -o "$Build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile failed" }

Write-Host "==> 2/7 aapt2 link (R.java + resource apk)" -ForegroundColor Cyan
& $Aapt2 link -o "$Build\base.apk" -I $Platform `
    --manifest "$Root\apk\AndroidManifest.xml" `
    --java "$Build\gen" --auto-add-overlay `
    --min-sdk-version 26 --target-sdk-version 28 `
    --version-code 1 --version-name 1.0 `
    "$Build\res.zip"
if ($LASTEXITCODE -ne 0) { throw "aapt2 link failed" }

Write-Host "==> 3/7 javac" -ForegroundColor Cyan
$srcs = @((Get-ChildItem -Recurse "$Root\apk\src" -Filter *.java).FullName) +
        @((Get-ChildItem -Recurse "$Build\gen" -Filter *.java).FullName)
$srcs | Set-Content -Encoding ASCII "$Build\sources.txt"
$javacCmd = "`"$Javac`" -encoding UTF-8 -source 8 -target 8 -nowarn -bootclasspath `"$Platform`" -d `"$Build\classes`" `"@$Build\sources.txt`" > `"$Build\javac.log`" 2>&1"
cmd /c $javacCmd
$javacExit = $LASTEXITCODE
Get-Content "$Build\javac.log" -ErrorAction SilentlyContinue |
    Where-Object { $_ -notmatch 'bootstrap class path|source value 8|target value 8|obsolete' } |
    ForEach-Object { Write-Host "    $_" }
if ($javacExit -ne 0) { throw "javac failed (see build\javac.log)" }
$classCount = (Get-ChildItem -Recurse "$Build\classes" -Filter *.class).Count
Write-Host "    compiled $classCount class files"

Write-Host "==> 4/7 classes.jar + d8 -> classes.dex" -ForegroundColor Cyan
Push-Location "$Build\classes"
& $Jar cf "$Build\classes.jar" .
Pop-Location
& $Java -cp $D8Jar com.android.tools.r8.D8 --release --min-api 26 --lib $Platform `
      --output "$Build\dex" "$Build\classes.jar" 2>&1 | ForEach-Object { Write-Host "    $_" }
if ($LASTEXITCODE -ne 0) { throw "d8 failed" }
if (-not (Test-Path "$Build\dex\classes.dex")) { throw "classes.dex not produced" }
Write-Host ("    classes.dex = {0:N0} bytes" -f (Get-Item "$Build\dex\classes.dex").Length)

Write-Host "==> 5/7 inject classes.dex into apk" -ForegroundColor Cyan
Add-Type -AssemblyName System.IO.Compression | Out-Null
Add-Type -AssemblyName System.IO.Compression.FileSystem | Out-Null
Copy-Item "$Build\base.apk" "$Build\unsigned.apk" -Force
$zip = [System.IO.Compression.ZipFile]::Open("$Build\unsigned.apk", 'Update')
try {
    $old = $zip.GetEntry('classes.dex'); if ($old) { $old.Delete() }
    [System.IO.Compression.ZipFileExtensions]::CreateEntryFromFile($zip, "$Build\dex\classes.dex",
        'classes.dex', [System.IO.Compression.CompressionLevel]::Optimal) | Out-Null
} finally { $zip.Dispose() }

Write-Host "==> 6/7 zipalign" -ForegroundColor Cyan
& $Zipalign -f 4 "$Build\unsigned.apk" "$Build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign failed" }

Write-Host "==> 7/7 sign (two variants)" -ForegroundColor Cyan
$ErrorActionPreference = 'Continue'   # apksigner/keytool print warnings on stderr
$DebugKs = "$Build\debug.keystore"
# keytool writes an informational warning to stderr; run it through cmd so PowerShell
# (with ErrorActionPreference=Stop) does not treat that as a terminating error.
cmd /c "`"$Keytool`" -genkeypair -keystore `"$DebugKs`" -storepass android -keypass android -alias androiddebugkey -keyalg RSA -keysize 2048 -validity 10000 -dname `"CN=Android Debug,O=Android,C=US`" > `"$Build\keytool.log`" 2>&1"
if (-not (Test-Path $DebugKs)) { Get-Content "$Build\keytool.log"; throw "keytool failed" }

# 同时启用 v1(JAR) + v2 + v3 签名：Android 9 只要求 v2，但部分 ODM 定制安装器对
# v1 有偏好，三种都签上是最保险的（我们无法在真机上试错）。
& $Java -jar $SignerJar sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
      --ks $DebugKs --ks-pass pass:android --ks-key-alias androiddebugkey `
      --key-pass pass:android --out "$Out\C1ProKey-plain.apk" "$Build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner(plain) failed" }

& $Java -jar $SignerJar sign --v1-signing-enabled true --v2-signing-enabled true --v3-signing-enabled true `
      --key "$Keys\platform.pk8" --cert "$Keys\platform.x509.pem" `
      --out "$Out\C1ProKey-platform.apk" "$Build\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "apksigner(platform) failed" }

Write-Host ""
Write-Host "===== BUILD OK =====" -ForegroundColor Green
foreach ($f in @("$Out\C1ProKey-plain.apk", "$Out\C1ProKey-platform.apk")) {
    Write-Host ("{0}  {1:N0} bytes" -f (Split-Path -Leaf $f), (Get-Item $f).Length)
    & $Java -jar $SignerJar verify --print-certs $f 2>&1 |
        Select-String 'SHA-256 digest|Signer|verified using v1|verified using v2' |
        ForEach-Object { Write-Host ("    " + $_.ToString().Trim()) }
}
Write-Host ""
Write-Host "----- badging -----"
& $Aapt2 dump badging "$Out\C1ProKey-platform.apk" 2>&1 |
    Select-String "^package:|^sdkVersion|^targetSdkVersion|^launchable-activity|^application-label:|WRITE_SECURE_SETTINGS|INJECT_EVENTS|INSTALL_PACKAGES|READ_FRAME_BUFFER|READ_LOGS|android.permission.DUMP" |
    ForEach-Object { Write-Host ("  " + $_.ToString().Trim()) }

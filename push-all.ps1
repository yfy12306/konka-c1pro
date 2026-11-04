$ErrorActionPreference = 'Continue'
$R = "C:\Users\2650380\Desktop\deepseek\konka-c1pro\repo"
Set-Location $R
git config core.compression 0
git config http.postBuffer 524288000

# 按 commit 顺序逐个推：每次只传新增对象，单个失败只需重试该个
$steps = @(
    @{ sha = "9575473"; name = "FongMi 44.7MB" },
    @{ sha = "38ecb67"; name = "MiracastReceiver 12.6MB" },
    @{ sha = "f5e0a84"; name = "LeanCast 5.4MB" },
    @{ sha = "9534710"; name = "AirPlayServer 27.3MB" }
)

$log = @()
foreach ($s in $steps) {
    $done = $false
    for ($i = 1; $i -le 12; $i++) {
        $sw = [Diagnostics.Stopwatch]::StartNew()
        $out = git push origin "$($s.sha):refs/heads/main" 2>&1 | Out-String
        $sw.Stop()
        if ($LASTEXITCODE -eq 0) {
            $msg = "[OK]   {0,-26} 第{1}次  {2:N0}s" -f $s.name, $i, $sw.Elapsed.TotalSeconds
            Write-Host $msg
            $log += $msg
            $done = $true
            break
        }
        else {
            $reason = ($out -split "`n" | Where-Object { $_ -match 'fatal|error|denied|reset|timed out|Could not|early EOF|RPC' } | Select-Object -First 1)
            $msg = "[retry] {0,-26} 第{1}次 {2:N0}s  {3}" -f $s.name, $i, $sw.Elapsed.TotalSeconds, "$reason".Trim()
            Write-Host $msg
            $log += $msg
            Start-Sleep -Seconds 10
        }
    }
    if (-not $done) {
        $msg = "[FAIL] {0} 12 次全败，跳过（后续 commit 依赖它，也会失败）" -f $s.name
        Write-Host $msg
        $log += $msg
        break
    }
}

Write-Host ""
Write-Host "=== 最终状态 ==="
$local = git rev-parse HEAD
$remote = git rev-parse origin/main 2>$null
Write-Host "  本地 HEAD : $local"
Write-Host "  远端 main : $remote"
Write-Host "  一致      : $(if ($local -eq $remote) { 'YES' } else { 'NO' })"
Write-Host ""
git log --oneline -6 | ForEach-Object { Write-Host "  $_" }
$log | Set-Content -Path "$R\..\push-log.txt"
Write-Host ""
Write-Host "日志已写到 konka-c1pro\push-log.txt"

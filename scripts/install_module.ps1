# StatusBarFix install script: build -> install -> fix EdXposed module path -> reboot
# Reason: "adb install -r" changes the /data/app/<pkg>-<hash>/ directory, while EdXposed
# caches ABSOLUTE paths in conf/modules.list, so the module silently fails to load
# ("File does not exist") unless we rewrite that list.
param(
    [switch]$NoBuild,
    [switch]$NoReboot
)
$ErrorActionPreference = 'Continue'

$adb = 'D:\mindows\bin\tool\Windows\adb.exe'
$apk = 'D:\mindows\work\StatusBarFix\statusbarfix.apk'
$pkg = 'com.kimi.statusbarfix'
$listPath = '/data/user_de/0/com.solohsu.android.edxp.manager/conf/modules.list'

if (-not $NoBuild) {
    Write-Host '== build =='
    & 'D:\mindows\work\build_module.ps1'
}

Write-Host '== install =='
& $adb install -r $apk 2>&1 | ForEach-Object { Write-Host $_ }
if ($LASTEXITCODE -ne 0) { throw 'install failed' }

$real = ((& $adb shell "pm path $pkg") -join '').Trim() -replace '^package:', ''
if (-not $real) { throw 'pm path failed' }
Write-Host "real apk path: $real"

Write-Host '== fix edxposed modules.list =='
$lines = & $adb shell "su -c 'cat $listPath'"
$new = @()
$found = $false
foreach ($l in $lines) {
    $t = $l.Trim()
    if ($t -match [regex]::Escape($pkg)) { $new += $real; $found = $true }
    elseif ($t) { $new += $t }
}
if (-not $found) { $new += $real }
$tmp = 'D:\mindows\work\_anr\modules.list.new'
Set-Content -LiteralPath $tmp -Value ($new -join "`n") -NoNewline -Encoding Ascii
& $adb push $tmp /data/local/tmp/modules.list.new | Out-Null
& $adb shell "su -c 'cp /data/local/tmp/modules.list.new $listPath; rm -f /data/local/tmp/modules.list.new'"
Write-Host 'modules.list now:'
& $adb shell "su -c 'cat $listPath'"

if (-not $NoReboot) {
    Write-Host '== reboot =='
    & $adb reboot
}
Write-Host 'DONE'

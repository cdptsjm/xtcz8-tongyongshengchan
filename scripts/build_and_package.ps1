# Build StatusBarFix APK, install it via adb (EdXposed), and package the Magisk module (system-level files only).
# Usage:
#   .\build_and_package.ps1                  # build APK + package module zip
#   .\build_and_package.ps1 -InstallXposed   # also install the APK via adb (EdXposed)
#   .\build_and_package.ps1 -InstallModule   # also push the module to /data/adb/modules/z8sbf + reboot
param([switch]$InstallXposed, [switch]$InstallModule)
$ErrorActionPreference = 'Stop'
$root = 'D:\mindows\work\StatusBarFix'
$mod = Join-Path $root 'magisk_module'
$zip = Join-Path $root 'Z8StatusBarFix_magisk.zip'
$tmpZip = Join-Path $root 'Z8StatusBarFix_magisk_new.zip'
$adb = 'D:\mindows\bin\tool\Windows\adb.exe'
Write-Host '== build module apk =='
& (Join-Path 'D:\mindows\work' 'build_module.ps1') | Select-Object -Last 2
if ($InstallXposed) {
    Write-Host '== install xposed module apk =='
    & (Join-Path 'D:\mindows\work' 'install_module.ps1') -NoBuild | Select-Object -Last 2
}
Write-Host '== package magisk module =='
Add-Type -AssemblyName System.IO.Compression.FileSystem
if (Test-Path $tmpZip) { Remove-Item $tmpZip -Force }
[System.IO.Compression.ZipFile]::CreateFromDirectory($mod, $tmpZip, [System.IO.Compression.CompressionLevel]::Optimal, $false)
$final = $zip
try {
    if (Test-Path $zip) { Remove-Item $zip -Force -ErrorAction Stop }
    Move-Item $tmpZip $zip -Force
} catch {
    $final = $tmpZip
    Write-Host 'WARN: target zip is locked, wrote to ' + $tmpZip
}
Write-Host ('PACKAGE_OK: ' + $final + ' (' + (Get-Item $final).Length + ' bytes)')
if ($InstallModule) {
    Write-Host '== install magisk module =='
    & $adb push $mod /data/local/tmp/z8sbf 2>&1 | Select-Object -Last 1
    & $adb shell "su -c 'rm -rf /data/adb/modules/z8sbf'"
    & $adb shell "su -c 'mv /data/local/tmp/z8sbf /data/adb/modules/z8sbf'"
    & $adb shell "su -c 'chmod 755 /data/adb/modules/z8sbf/service.sh'"
    & $adb shell "su -c 'chown -R root:root /data/adb/modules/z8sbf'"
    & $adb reboot
    Write-Host 'INSTALL_OK: rebooted'
}

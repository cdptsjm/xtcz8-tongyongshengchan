# Z8 状态栏修复模块构建脚本 (PowerShell 版, 等价于 build_module.sh)
# 用法: pwsh -File build_module.ps1
$ErrorActionPreference = 'Stop'

$root = 'D:\mindows\work'
$TC = Join-Path $root 'toolchain'
$BT = Join-Path $TC 'android-14'
$AJAR = Join-Path $TC 'android-8.1.0\android.jar'
$JDK = Join-Path $TC 'jdk-17.0.21.1+2\bin'
$P = Join-Path $root 'StatusBarFix'
$B = Join-Path $P 'build'

if (Test-Path $B) { Remove-Item -Recurse -Force $B }
New-Item -ItemType Directory -Force -Path (Join-Path $B 'stubclasses'), (Join-Path $B 'classes'), (Join-Path $B 'dex') | Out-Null

Write-Host '== [1/6] aapt2 link =='
& (Join-Path $BT 'aapt2.exe') link -o (Join-Path $B 'unsigned.apk') -I $AJAR `
    --manifest (Join-Path $P 'AndroidManifest.xml') -A (Join-Path $P 'assets') `
    --min-sdk-version 27 --target-sdk-version 27
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '== [2/6] javac stubs =='
$stubFiles = @(Get-ChildItem -Recurse -File -LiteralPath (Join-Path $P 'stub') -Filter *.java | ForEach-Object { $_.FullName })
$ErrorActionPreference = 'Continue'
& (Join-Path $JDK 'javac.exe') -encoding UTF-8 --release 8 -d (Join-Path $B 'stubclasses') -cp $AJAR @stubFiles
$rc = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($rc -ne 0) { throw 'javac stubs failed' }

Write-Host '== [3/6] javac module =='
$srcFiles = @(Get-ChildItem -Recurse -File -LiteralPath (Join-Path $P 'src') -Filter *.java | ForEach-Object { $_.FullName })
$ErrorActionPreference = 'Continue'
& (Join-Path $JDK 'javac.exe') -encoding UTF-8 --release 8 -d (Join-Path $B 'classes') -cp "$AJAR;$(Join-Path $B 'stubclasses')" @srcFiles
$rc = $LASTEXITCODE
$ErrorActionPreference = 'Stop'
if ($rc -ne 0) { throw 'javac module failed' }

Write-Host '== [4/6] d8 =='
$classFiles = @(Get-ChildItem -Recurse -File -LiteralPath (Join-Path $B 'classes\com\kimi\statusbarfix') -Filter *.class | ForEach-Object { $_.FullName })
& (Join-Path $JDK 'java.exe') -cp (Join-Path $BT 'lib\d8.jar') com.android.tools.r8.D8 --release `
    --min-api 27 --lib $AJAR --classpath (Join-Path $B 'stubclasses') `
    --output (Join-Path $B 'dex') @classFiles
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '== [5/6] add classes.dex =='
Add-Type -AssemblyName System.IO.Compression
Add-Type -AssemblyName System.IO.Compression.FileSystem
$unsigned = Join-Path $B 'unsigned.apk'
$tmp = Join-Path $B 'tmp.apk'
Copy-Item $unsigned $tmp -Force
$entries = @()
$zin = [System.IO.Compression.ZipFile]::OpenRead($tmp)
foreach ($e in $zin.Entries) {
    $ms = New-Object System.IO.MemoryStream
    $si = $e.Open(); $si.CopyTo($ms); $si.Close()
    $entries += [PSCustomObject]@{ Name = $e.FullName; Data = $ms.ToArray(); Time = $e.LastWriteTime }
    $ms.Dispose()
}
$zin.Dispose()
Remove-Item $unsigned -Force
$dexBytes = [System.IO.File]::ReadAllBytes((Join-Path $B 'dex\classes.dex'))
$zout = [System.IO.Compression.ZipFile]::Open($unsigned, [System.IO.Compression.ZipArchiveMode]::Create)
foreach ($item in $entries) {
    $ne = $zout.CreateEntry($item.Name, [System.IO.Compression.CompressionLevel]::Optimal)
    $ne.LastWriteTime = $item.Time
    $so = $ne.Open(); $so.Write($item.Data, 0, $item.Data.Length); $so.Dispose()
}
$ne = $zout.CreateEntry('classes.dex', [System.IO.Compression.CompressionLevel]::Optimal)
$so = $ne.Open(); $so.Write($dexBytes, 0, $dexBytes.Length); $so.Dispose()
$zout.Dispose()
Remove-Item $tmp -Force
Write-Host 'dex added'

Write-Host '== [6/6] sign =='
if (-not (Test-Path (Join-Path $TC 'debug.jks'))) {
    & (Join-Path $JDK 'keytool.exe') -genkeypair -v -keystore (Join-Path $TC 'debug.jks') -alias debug `
        -keyalg RSA -keysize 2048 -validity 10950 -storepass android -keypass android `
        -dname 'CN=Debug,O=Kimi,C=CN'
}
$outApk = Join-Path $P 'statusbarfix.apk'
if (Test-Path ($outApk + '.idsig')) { Remove-Item ($outApk + '.idsig') -Force }
& (Join-Path $JDK 'java.exe') -cp (Join-Path $BT 'lib\apksigner.jar') com.android.apksigner.ApkSignerTool sign `
    --ks (Join-Path $TC 'debug.jks') --ks-pass pass:android --key-pass pass:android `
    --out $outApk $unsigned
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

$size = (Get-Item $outApk).Length
Write-Host "BUILD_OK: $outApk ($size bytes)"

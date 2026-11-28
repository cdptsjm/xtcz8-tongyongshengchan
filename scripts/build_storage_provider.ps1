# Build the minimal ExternalStorageProvider APK (internal storage DocumentsProvider)
$ErrorActionPreference = 'Stop'

$root = 'D:\mindows\work'
$TC = Join-Path $root 'toolchain'
$BT = Join-Path $TC 'android-14'
$AJAR = Join-Path $TC 'android-8.1.0\android.jar'
$JDK = Join-Path $TC 'jdk-17.0.21.1+2\bin'
$P = Join-Path $root 'StorageProvider'
$B = Join-Path $P 'build'

if (Test-Path $B) { Remove-Item -Recurse -Force $B }
New-Item -ItemType Directory -Force -Path (Join-Path $B 'classes'), (Join-Path $B 'dex') | Out-Null

Write-Host '== aapt2 link =='
& (Join-Path $BT 'aapt2.exe') link -o (Join-Path $B 'unsigned.apk') -I $AJAR `
    --manifest (Join-Path $P 'AndroidManifest.xml') `
    --min-sdk-version 19 --target-sdk-version 22
if ($LASTEXITCODE -ne 0) { throw 'aapt2 link failed' }

Write-Host '== javac =='
$src = @(Get-ChildItem -Recurse -File -LiteralPath (Join-Path $P 'src') -Filter *.java | ForEach-Object { $_.FullName })
& (Join-Path $JDK 'javac.exe') -encoding UTF-8 --release 8 -d (Join-Path $B 'classes') -cp $AJAR @src
if ($LASTEXITCODE -ne 0) { throw 'javac failed' }

Write-Host '== d8 =='
$classes = @(Get-ChildItem -Recurse -File -LiteralPath (Join-Path $B 'classes') -Filter *.class | ForEach-Object { $_.FullName })
& (Join-Path $JDK 'java.exe') -cp (Join-Path $BT 'lib\d8.jar') com.android.tools.r8.D8 --release `
    --min-api 19 --lib $AJAR --output (Join-Path $B 'dex') @classes
if ($LASTEXITCODE -ne 0) { throw 'd8 failed' }

Write-Host '== add classes.dex =='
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

Write-Host '== sign =='
$outApk = Join-Path $P 'ExternalStorageProvider.apk'
if (Test-Path $outApk) { Remove-Item $outApk -Force }
if (Test-Path ($outApk + '.idsig')) { Remove-Item ($outApk + '.idsig') -Force }
& (Join-Path $JDK 'java.exe') -cp (Join-Path $BT 'lib\apksigner.jar') com.android.apksigner.ApkSignerTool sign `
    --ks (Join-Path $TC 'debug.jks') --ks-pass pass:android --key-pass pass:android `
    --out $outApk $unsigned
if ($LASTEXITCODE -ne 0) { throw 'apksigner failed' }

Write-Host ("BUILD_OK: $outApk (" + (Get-Item $outApk).Length + " bytes)")

param([string]$manifest = "D:\mindows\work\StatusBarFix\AndroidManifest.xml")
$enc = New-Object System.Text.UTF8Encoding($false)
$t = [System.IO.File]::ReadAllText($manifest, $enc)
$m = [regex]::Match($t, 'android:versionCode="(\d+)"')
if (-not $m.Success) { throw "versionCode not found" }
$code = [int]$m.Groups[1].Value + 1
$t = $t.Replace($m.Value, ('android:versionCode="' + $code + '"'))
$m2 = [regex]::Match($t, 'android:versionName="([^"]+)"')
if ($m2.Success) {
    $name = $m2.Groups[1].Value
    $parts = $name.Split('.')
    if ($parts.Length -ge 3) { $parts[2] = [string]([int]$parts[2] + 1) }
    else { $parts = @($parts + '1') }
    $newName = ($parts -join '.')
    $t = $t.Replace($m2.Value, ('android:versionName="' + $newName + '"'))
} else { $newName = '?' }
[System.IO.File]::WriteAllText($manifest, $t, $enc)
Write-Output ("versionCode=" + $code + " versionName=" + $newName)
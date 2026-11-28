# Commit and push the current changes to GitHub via SSH.
# Usage: .\scripts\push.ps1 -Message "your message"
param([string]$Message = "Update")
$ErrorActionPreference = "Stop"
$key = $env:GIT_SSH_KEY
if (-not $key) { $key = "D:\mindows\work\_anr\sshkey\key" }
$wrap = Join-Path $env:TEMP "z8sbf_sshwrap.bat"
$content = "@echo off`r`n""C:\Windows\System32\OpenSSH\ssh.exe"" -i ""$key"" -o IdentitiesOnly=yes -o StrictHostKeyChecking=no -o UserKnownHostsFile=NUL %*`r`n"
[System.IO.File]::WriteAllText($wrap, $content)
$env:GIT_SSH = $wrap
$env:GIT_SSH_VARIANT = "ssh"
git add -A
git commit -m $Message
if ($LASTEXITCODE -ne 0) { Write-Host "nothing to commit" }
git push
Write-Host "pushed"

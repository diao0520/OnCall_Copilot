#Requires -Version 7.4
param([switch]$DownloadOnly)
$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
$target = Join-Path $root '.local/model-deployment/downloads/DockerDesktopInstaller.exe'
New-Item -ItemType Directory -Path (Split-Path -Parent $target) -Force | Out-Null
[xml]$feed = (Invoke-WebRequest 'https://desktop.docker.com/win/main/amd64/appcast.xml' -TimeoutSec 30).Content
$item = $feed.rss.channel.item | Select-Object -First 1
$uri = [uri]$item.enclosure.GetAttribute('url')
if ($uri.Scheme -ne 'https' -or $uri.Host -ne 'desktop.docker.com') { throw '不是官方Docker发行地址' }
if (-not (Test-Path -LiteralPath $target) -or (Get-Item -LiteralPath $target).Length -ne [long]$item.enclosure.GetAttribute('length')) {
    $downloadUri = $uri.AbsoluteUri.Replace(' ', '%20')
    $proxy = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction SilentlyContinue
    $curlArgs = @('--location','--fail','--retry','3','--retry-all-errors','--connect-timeout','20','--continue-at','-','--output',$target,'--silent','--show-error',$downloadUri)
    if ($proxy.ProxyEnable -eq 1 -and $proxy.ProxyServer -match '^127\.0\.0\.1:[0-9]{2,5}$') { $curlArgs = @('--proxy',('http://' + $proxy.ProxyServer)) + $curlArgs }
    & curl.exe @curlArgs
    if ($LASTEXITCODE -ne 0 -and ((Get-Item -LiteralPath $target -ErrorAction SilentlyContinue).Length -ne [long]$item.enclosure.GetAttribute('length'))) { throw '官方安装包下载未完成，保留断点供重试' }
}
$sig = Get-AuthenticodeSignature -LiteralPath $target
if ($sig.Status -ne 'Valid' -or $sig.SignerCertificate.Subject -notmatch 'Docker') { throw 'Docker安装包官方数字签名验证失败，未执行' }
if ($DownloadOnly) { Write-Output 'Docker官方安装包已下载且签名有效。'; return }
# No --accept-license: first-run terms remain a user-controlled action.
$p = Start-Process -FilePath $target -Verb RunAs -ArgumentList @('install','--quiet','--backend=wsl-2') -WindowStyle Hidden -Wait -PassThru
if ($p.ExitCode -ne 0) { throw "Docker安装未成功结束：$($p.ExitCode)" }
Write-Output 'Docker Desktop已安装。首次启动若要求协议确认，请在本机阅读并确认；若WSL要求重启，先保存工作后重启。脚本不会自动重启。'

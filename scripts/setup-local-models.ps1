#Requires -Version 7.4
param(
    [ValidatePattern('^[A-Za-z0-9._:/-]{1,160}$')] [string]$EmbeddingModel = 'qwen3-embedding:0.6b',
    [ValidatePattern('^[A-Za-z0-9._:/-]{1,160}$')] [string]$ChatModel = 'qwen3:1.7b',
    [switch]$SkipPull
)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $projectRoot '.local/model-deployment'
$releasePath = Join-Path $runtime 'ollama-release.json'
$downloadPath = Join-Path $runtime 'downloads/ollama-windows-amd64.zip'
$installPath = Join-Path $runtime 'ollama'
$completePath = Join-Path $installPath '.oncall-install-complete.json'
if (-not (Test-Path -LiteralPath $releasePath)) {
    New-Item -ItemType Directory -Path $runtime -Force | Out-Null
    $official = Invoke-RestMethod -Uri 'https://api.github.com/repos/ollama/ollama/releases/tags/v0.40.13' -Headers @{ 'User-Agent'='OnCall-Copilot-Setup'; Accept='application/vnd.github+json' } -TimeoutSec 30
    $asset = @($official.assets | Where-Object name -EQ 'ollama-windows-amd64.zip')
    if ($official.tag_name -ne 'v0.40.13' -or $asset.Count -ne 1 -or $asset[0].digest -notmatch '^sha256:[a-f0-9]{64}$') { throw '无法从官方发布API确认固定版本运行时及摘要，未下载安装' }
    @{ tag=$official.tag_name; name=$asset[0].name; url=$asset[0].browser_download_url; size=$asset[0].size; digest=$asset[0].digest } | ConvertTo-Json | Set-Content -LiteralPath $releasePath -Encoding utf8
}
$release = Get-Content -LiteralPath $releasePath -Raw | ConvertFrom-Json
$uri = [Uri]$release.url
if ($uri.Scheme -ne 'https' -or $uri.Host -ne 'github.com' -or $uri.AbsolutePath -notmatch '^/ollama/ollama/releases/download/v[0-9.]+/ollama-windows-amd64\.zip$' -or $release.digest -notmatch '^sha256:[a-f0-9]{64}$') { throw 'Ollama发行元数据不是预期官方来源或摘要格式' }
New-Item -ItemType Directory -Path (Split-Path -Parent $downloadPath) -Force | Out-Null
$installed = $false
if (Test-Path -LiteralPath $completePath) {
    $complete = Get-Content -Raw -LiteralPath $completePath | ConvertFrom-Json
    if ($complete.digest -eq $release.digest -and (Test-Path -LiteralPath (Join-Path $installPath 'ollama.exe'))) { $installed=$true }
    else { throw '已安装运行时与本次发行元数据不一致；请先停止服务并人工核对，不自动覆盖' }
}
if (-not $installed) {
    if ((Test-Path -LiteralPath $installPath) -and (Get-ChildItem -LiteralPath $installPath -Force | Select-Object -First 1)) { throw 'Ollama目标目录已有未标记完成的文件，请先核对部分解压结果；不会覆盖' }
    $download = Get-Item -LiteralPath $downloadPath -ErrorAction SilentlyContinue
    if ($null -eq $download -or $download.Length -ne [long]$release.size) {
        Write-Output '正在下载官方Ollama Windows运行时，支持断点续传；大文件可能需要较长时间。'
        & curl.exe --location --fail --retry 3 --connect-timeout 20 --continue-at - --output $downloadPath --silent --show-error $release.url
        if ($LASTEXITCODE -ne 0) { throw '官方下载尚未完成，保留部分文件供下次断点续传' }
    }
    if ((Get-Item -LiteralPath $downloadPath).Length -ne [long]$release.size) { throw '官方运行时文件长度不匹配，未解压执行' }
    $actual = (Get-FileHash -LiteralPath $downloadPath -Algorithm SHA256).Hash.ToLowerInvariant()
    if ('sha256:'+$actual -ne $release.digest) { throw '官方运行时SHA256不匹配，未解压执行' }
    # No existing installation is replaced; the marker is written only after complete extraction.
    Expand-Archive -LiteralPath $downloadPath -DestinationPath $installPath
    if (-not (Test-Path -LiteralPath (Join-Path $installPath 'ollama.exe'))) { throw '官方ZIP解压后缺少ollama.exe，未标记安装完成' }
    @{ version=$release.tag; digest=$release.digest; installedAt=[DateTime]::UtcNow.ToString('o') } | ConvertTo-Json | Set-Content -LiteralPath $completePath -Encoding utf8
    Write-Output '官方运行时SHA256校验、完整解压和安装标记已完成。'
}
& (Join-Path $PSScriptRoot 'ollama-local.ps1') -Action start
if ($SkipPull) { Write-Output '已跳过模型下载。'; return }
foreach ($modelName in @($EmbeddingModel,$ChatModel) | Select-Object -Unique) {
    Write-Output "正在拉取本地模型：$modelName。Ollama会校验模型层，重复执行可复用已下载文件。"
    $payload = @{ model=$modelName; stream=$false } | ConvertTo-Json -Compress
    try { $response = Invoke-RestMethod -Uri 'http://127.0.0.1:11434/api/pull' -Method Post -ContentType 'application/json' -Body $payload -TimeoutSec 3600 }
    catch { throw "模型$modelName尚未拉取完成，服务和已下载文件已保留，可重新执行。" }
    if ($response.status -ne 'success') { throw "模型$modelName未返回成功状态，未宣称部署完成。" }
    Write-Output "模型$modelName已拉取并由Ollama校验完成。"
}
Write-Output '两类本地模型已准备；仍需按LOCAL-MODELS.md执行真实Embedding与聊天响应验收。'

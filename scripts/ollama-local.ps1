#Requires -Version 7.4
param([ValidateSet('start','stop','status')] [string]$Action = 'status')
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $projectRoot '.local/model-deployment'
$executable = Join-Path $runtime 'ollama/ollama.exe'
$statePath = Join-Path $runtime 'ollama-process.json'
$modelPath = Join-Path $runtime 'models'
$baseUri = 'http://127.0.0.1:11434'
$state = $null
if (Test-Path -LiteralPath $statePath -PathType Leaf) {
    try { $state = Get-Content -Raw -LiteralPath $statePath | ConvertFrom-Json } catch { throw 'Ollama进程记录不合法，请先核对.local/model-deployment/ollama-process.json' }
}
function Get-OwnedProcess {
    if ($null -eq $state -or [int]$state.processId -le 0) { return $null }
    $entry = Get-Process -Id ([int]$state.processId) -ErrorAction SilentlyContinue
    if ($null -eq $entry) { return $null }
    try {
        if ([IO.Path]::GetFullPath($entry.Path) -ine [IO.Path]::GetFullPath($executable)) { return $null }
        if ($entry.StartTime.ToUniversalTime().Ticks.ToString() -ne [string]$state.startTimeUtcTicks) { return $null }
        return $entry
    } catch { return $null }
}
function Test-Listening {
    $socket = [Net.Sockets.TcpClient]::new()
    try {
        $attempt = $socket.ConnectAsync('127.0.0.1',11434)
        return $attempt.Wait(1000) -and $socket.Connected
    } catch { return $false } finally { $socket.Dispose() }
}
function Get-Version {
    try {
        $response = Invoke-RestMethod -Uri "$baseUri/api/version" -TimeoutSec 2
        if ($response.version -is [string] -and $response.version -match '^[0-9]+\.[0-9]+\.[0-9]+') { return $response.version }
    } catch {}
    return $null
}
function Wait-Ready {
    for ($iteration=0; $iteration -lt 120; $iteration++) {
        if ($null -eq (Get-OwnedProcess)) { throw '本项目Ollama已退出，请检查.local/model-deployment/ollama.err.log' }
        $version = Get-Version
        if ($null -ne $version) { return $version }
        Start-Sleep -Milliseconds 500
    }
    throw 'Ollama在60秒内未就绪，进程记录和日志已保留便于排查'
}
$owned = Get-OwnedProcess
if ($Action -eq 'status') {
    $listening = Test-Listening
    Write-Output ([pscustomobject]@{ endpoint=$baseUri; projectOwned=($null -ne $owned); listening=$listening; version=(Get-Version); modelsDirectory=$modelPath })
    if ($listening -and $null -eq $owned) { Write-Output '11434已有服务，但不属于本项目记录；不会自动停止或覆盖它。' }
    return
}
if ($Action -eq 'stop') {
    if ($null -eq $owned) {
        Write-Output '未发现本项目拥有的Ollama进程，未终止任何其他服务。'
        return
    }
    # CLI stop is directed only at the already verified project-owned loopback server.
    try {
        $loaded = Invoke-RestMethod -Uri "$baseUri/api/ps" -TimeoutSec 3
        foreach ($model in $loaded.models) {
            if ($model.name -notmatch '^[A-Za-z0-9._:/-]{1,160}$') { continue }
            $info = [Diagnostics.ProcessStartInfo]::new()
            $info.FileName = $executable
            $info.ArgumentList.Add('stop')
            $info.ArgumentList.Add([string]$model.name)
            $info.UseShellExecute = $false
            $info.CreateNoWindow = $true
            $info.RedirectStandardOutput = $true
            $info.RedirectStandardError = $true
            $info.Environment['OLLAMA_HOST'] = '127.0.0.1:11434'
            $unload = [Diagnostics.Process]::Start($info)
            if (-not $unload.WaitForExit(15000)) { $unload.Kill() }
            $unload.Dispose()
        }
    } catch { Write-Output '模型卸载未完成，将仅停止已确认归属的本项目服务。' }
    # Re-check PID identity after network activity to avoid PID reuse.
    $owned = Get-OwnedProcess
    if ($null -ne $owned) { Stop-Process -Id $owned.Id -Force; Wait-Process -Id $owned.Id -Timeout 10 -ErrorAction SilentlyContinue }
    Remove-Item -LiteralPath $statePath -ErrorAction SilentlyContinue
    Write-Output '本项目Ollama服务已停止，模型文件保留。'
    return
}
if ($null -ne $owned) {
    Write-Output "本项目Ollama已运行，版本 $(Wait-Ready)。"
    return
}
if (Test-Listening) { throw '11434端口已有非本项目服务；未覆盖。请先明确复用方案或手工调整端口。' }
if (-not (Test-Path -LiteralPath $executable -PathType Leaf)) { throw '未找到本项目Ollama运行时，请先运行./scripts/setup-local-models.ps1' }
New-Item -ItemType Directory -Path $runtime,$modelPath -Force | Out-Null
$childEnvironment = @{
    OLLAMA_HOST = '127.0.0.1:11434'
    OLLAMA_MODELS = $modelPath
    OLLAMA_NUM_PARALLEL = '1'
    OLLAMA_MAX_LOADED_MODELS = '1'
    OLLAMA_CONTEXT_LENGTH = '2048'
    OLLAMA_VULKAN = '0'
    OLLAMA_NO_CLOUD = 'true'
}
$internet = Get-ItemProperty 'HKCU:\Software\Microsoft\Windows\CurrentVersion\Internet Settings' -ErrorAction SilentlyContinue
if ($internet.ProxyEnable -eq 1 -and $internet.ProxyServer -match '^127\.0\.0\.1:[0-9]{2,5}$') {
    $childEnvironment['HTTPS_PROXY'] = 'http://' + $internet.ProxyServer
    $childEnvironment['NO_PROXY'] = 'localhost,127.0.0.1,::1'
}
$started = Start-Process -FilePath $executable -ArgumentList 'serve' -Environment $childEnvironment -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime 'ollama.out.log') -RedirectStandardError (Join-Path $runtime 'ollama.err.log')
$actualProcess = Get-Process -Id $started.Id
$state = @{ processId=$started.Id; startTimeUtcTicks=$actualProcess.StartTime.ToUniversalTime().Ticks.ToString(); executable=[IO.Path]::GetFullPath($executable); endpoint=$baseUri }
$state | ConvertTo-Json | Set-Content -LiteralPath $statePath -Encoding utf8
$version = Wait-Ready
Write-Output "本项目Ollama已就绪：$baseUri，版本$version；模型保存在项目.local。"

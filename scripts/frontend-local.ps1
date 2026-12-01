param([ValidateSet('start','stop','status')] [string]$Action = 'status', [int]$Port = 5173)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$webRoot = Join-Path $projectRoot 'oncall-web'
. (Join-Path $PSScriptRoot 'load-env.ps1')

# 运行态文件统一放 .local（已在 .gitignore 中）。
$runtime = Join-Path $projectRoot '.local/frontend'
$stateFile = Join-Path $runtime 'processes.json'
$dist = Join-Path $webRoot 'dist'

$state = @{ pid = 0 }
if (Test-Path -LiteralPath $stateFile) {
    $saved = Get-Content -Raw -LiteralPath $stateFile | ConvertFrom-Json
    $state.pid = [int]$saved.pid
}

# 只认归属明确的本项目进程：可执行文件是 node，且命令行里出现本项目 oncall-web 的绝对路径。
# 不按端口或进程名判断，避免误停用户其他的 Node 服务。
function Test-Owned([int]$ProcessNumber) {
    if ($ProcessNumber -le 0) { return $false }
    $entry = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessNumber" -ErrorAction SilentlyContinue
    if ($null -eq $entry) { return $false }
    if ($entry.Name -ine 'node.exe') { return $false }
    $command = $entry.CommandLine.Replace('\', '/')
    $expectedRoot = $webRoot.Replace('\', '/')
    return $command.Contains($expectedRoot)
}

function Save-State {
    New-Item -ItemType Directory -Path $runtime -Force | Out-Null
    $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
}

# npm.cmd 只是外壳，真正监听端口的是它派生出来的 vite 子进程，
# 所以不能保存 Start-Process 返回的 PID，只能按端口反查监听者再校验归属。
function Get-OwnedListener([int]$PortNumber) {
    $connection = Get-NetTCPConnection -LocalPort $PortNumber -State Listen -ErrorAction SilentlyContinue |
        Select-Object -First 1
    if ($null -eq $connection) { return 0 }
    $candidate = [int]$connection.OwningProcess
    if (Test-Owned $candidate) { return $candidate }
    return 0
}

function Resolve-RunningPid {
    $listener = Get-OwnedListener $Port
    if ($listener -gt 0) { return $listener }
    if (Test-Owned $state.pid) { return $state.pid }
    return 0
}

function Test-Port([int]$PortNumber) {
    $client = [Net.Sockets.TcpClient]::new()
    try { $client.Connect('127.0.0.1', $PortNumber); return $true } catch { return $false } finally { $client.Dispose() }
}

function Wait-Port([int]$PortNumber) {
    for ($index = 0; $index -lt 80; $index++) {
        if (Test-Port $PortNumber) { return }
        Start-Sleep -Milliseconds 250
    }
    throw "前端端口${PortNumber}未就绪，请检查 ${runtime} 中的日志"
}

if ($Action -eq 'status') {
    $running = Resolve-RunningPid
    if ($running -gt 0 -and $state.pid -ne $running) {
        $state.pid = $running
        Save-State
    }
    Write-Output ([pscustomobject]@{
            running = $running -gt 0
            pid     = $running
            port    = $Port
            address = "http://127.0.0.1:$Port"
            dist    = if (Test-Path -LiteralPath $dist) { $dist } else { '(未构建)' }
        })
    return
}

if ($Action -eq 'stop') {
    $stopping = Resolve-RunningPid
    if ($stopping -le 0) {
        $state.pid = 0
        Save-State
        Write-Output '本项目前端未在运行，未停止任何进程。'
        return
    }
    Stop-Process -Id $stopping -Force
    Wait-Process -Id $stopping -Timeout 15 -ErrorAction SilentlyContinue
    for ($index = 0; $index -lt 40; $index++) {
        if (-not (Test-Port $Port)) { break }
        Start-Sleep -Milliseconds 250
    }
    $state.pid = 0
    Save-State
    Write-Output "本项目前端已停止（PID $stopping），未影响其他 Node 服务。"
    return
}

# start：用 vite preview 运行已构建的 dist，并按 vite.config.ts 的 preview.proxy 代理到后端。
$existing = Resolve-RunningPid
if ($existing -gt 0) {
    $state.pid = $existing
    Save-State
    Write-Output "本项目前端已在运行（PID $existing），未重复启动。"
    return
}
if (-not (Test-Path -LiteralPath (Join-Path $dist 'index.html'))) {
    throw "未找到前端产物 $dist；请先在 oncall-web 目录执行 npm run build"
}
if (Test-Port $Port) {
    throw "端口${Port}已被其他进程占用，未启动或终止该进程"
}

$npm = (Get-Command 'npm.cmd' -ErrorAction SilentlyContinue)
if ($null -eq $npm) { $npm = Get-Command 'npm' -ErrorAction SilentlyContinue }
if ($null -eq $npm) { throw '未找到 npm，请确认 Node.js 已安装并在 PATH 中' }

New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$arguments = @('run', 'preview', '--', '--port', "$Port", '--strictPort')
$started = Start-Process -FilePath $npm.Source -ArgumentList $arguments -WorkingDirectory $webRoot -PassThru -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $runtime 'frontend.out.log') `
    -RedirectStandardError (Join-Path $runtime 'frontend.err.log')
Wait-Port $Port
# 记录真正监听端口的 vite 进程，而不是 npm 外壳。
$listener = Resolve-RunningPid
if ($listener -le 0) { $listener = $started.Id }
$state.pid = $listener
Save-State
Write-Output "本项目前端已启动（PID $listener），地址 http://127.0.0.1:$Port"

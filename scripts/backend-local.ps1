param([ValidateSet('start','stop','status')] [string]$Action = 'status', [ValidateSet('local','mysql')] [string]$Profile = 'mysql', [int]$Port = 8080)
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'load-env.ps1')

# 运行态文件统一放 .local（已在 .gitignore 中），不污染工作区。
$runtime = Join-Path $projectRoot '.local/backend'
$stateFile = Join-Path $runtime 'processes.json'
$jar = Join-Path $projectRoot 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar'
$javaCommand = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }

$state = @{ pid = 0 }
if (Test-Path -LiteralPath $stateFile) {
    $saved = Get-Content -Raw -LiteralPath $stateFile | ConvertFrom-Json
    $state.pid = [int]$saved.pid
}

# 只认归属明确的本项目进程：可执行文件是 java，且命令行里出现本项目 JAR 的绝对路径。
# 不按端口或进程名判断，避免误停用户其他的 Java 服务。
function Test-Owned([int]$ProcessNumber) {
    if ($ProcessNumber -le 0) { return $false }
    $entry = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessNumber" -ErrorAction SilentlyContinue
    if ($null -eq $entry) { return $false }
    $expected = (Get-Command $javaCommand -ErrorAction SilentlyContinue).Source
    if ($null -eq $expected) { return $false }
    if ($entry.ExecutablePath -ine $expected) { return $false }
    $command = $entry.CommandLine.Replace('\', '/')
    $expectedJar = $jar.Replace('\', '/')
    return $command.Contains($expectedJar)
}

function Save-State {
    New-Item -ItemType Directory -Path $runtime -Force | Out-Null
    $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8
}

function Test-Port([int]$PortNumber) {
    $client = [Net.Sockets.TcpClient]::new()
    try { $client.Connect('127.0.0.1', $PortNumber); return $true } catch { return $false } finally { $client.Dispose() }
}

function Wait-Port([int]$PortNumber) {
    for ($index = 0; $index -lt 120; $index++) {
        if (Test-Port $PortNumber) { return }
        Start-Sleep -Milliseconds 500
    }
    throw "后端端口${PortNumber}未就绪，请检查 ${runtime} 中的日志"
}

if ($Action -eq 'status') {
    $running = Test-Owned $state.pid
    Write-Output ([pscustomobject]@{
            running = $running
            pid     = if ($running) { $state.pid } else { 0 }
            port    = $Port
            address = "http://127.0.0.1:$Port"
            jar     = if (Test-Path -LiteralPath $jar) { $jar } else { '(未构建)' }
        })
    return
}

if ($Action -eq 'stop') {
    if (-not (Test-Owned $state.pid)) {
        $state.pid = 0
        Save-State
        Write-Output '本项目后端未在运行，未停止任何进程。'
        return
    }
    $stopping = $state.pid
    Stop-Process -Id $stopping -Force
    Wait-Process -Id $stopping -Timeout 15 -ErrorAction SilentlyContinue
    for ($index = 0; $index -lt 40; $index++) {
        if (-not (Test-Port $Port)) { break }
        Start-Sleep -Milliseconds 250
    }
    $state.pid = 0
    Save-State
    Write-Output "本项目后端已停止（PID $stopping），未影响其他 Java、MySQL 或 MQ 服务。"
    return
}

# start
if (Test-Owned $state.pid) {
    Write-Output "本项目后端已在运行（PID $($state.pid)），未重复启动。"
    return
}
if (-not (Test-Path -LiteralPath $jar)) {
    throw "未找到运行包 $jar；请先执行 mvn -pl alert-service -am package -DskipTests，或使用 scripts/dev.ps1 构建并前台启动"
}
if (Test-Port $Port) {
    throw "端口${Port}已被其他进程占用，未启动或终止该进程"
}
if ($Profile -eq 'mysql') {
    foreach ($name in @('ONCALL_DB_USER', 'ONCALL_DB_PASSWORD')) {
        if (-not [Environment]::GetEnvironmentVariable($name)) { throw "缺少MySQL配置: $name；请先运行node scripts/setup-mysql.mjs" }
    }
}
foreach ($name in @('ONCALL_WEBHOOK_SECRET', 'ONCALL_ADMIN_PASSWORD', 'ONCALL_OPERATOR_PASSWORD')) {
    if (-not [Environment]::GetEnvironmentVariable($name)) { throw "缺少环境变量: $name" }
}
if ($Profile -eq 'local') { $env:ONCALL_MESSAGING_MODE = 'local' }

New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$arguments = @('-jar', ('"' + $jar + '"'), "--spring.profiles.active=$Profile", "--server.port=$Port")
$started = Start-Process -FilePath $javaCommand -ArgumentList $arguments -PassThru -WindowStyle Hidden `
    -RedirectStandardOutput (Join-Path $runtime 'backend.out.log') `
    -RedirectStandardError (Join-Path $runtime 'backend.err.log')
$state.pid = $started.Id
Save-State
Wait-Port $Port
Write-Output "本项目后端已启动（PID $($state.pid)，profile=$Profile），地址 http://127.0.0.1:$Port"

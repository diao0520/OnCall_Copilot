param([ValidateSet('start','stop','status','broker-stop','broker-start')] [string]$Action = 'status', [string]$JavaHome = $(if($env:JAVA_HOME){$env:JAVA_HOME}else{''}), [ValidatePattern('^[A-Za-z0-9_-]{1,100}$')] [string]$TicketTopic = 'oncall-ticket-event')
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $projectRoot '.local/rocketmq-runtime'
$stateFile = Join-Path $runtime 'processes.json'
$java = Join-Path $JavaHome 'bin/java.exe'
$lib = (Join-Path $runtime 'lib/*').Replace('\','/')
if (-not (Test-Path -LiteralPath $java)) { throw '请通过-JavaHome指定可用的JDK17目录' }
if (-not (Test-Path -LiteralPath (Join-Path $runtime 'lib/rocketmq-broker-5.5.1.jar'))) { throw '请先运行./scripts/prepare-rocketmq.ps1' }
$state = @{ namesrv = 0; broker = 0 }
if (Test-Path -LiteralPath $stateFile) { $saved = Get-Content -Raw -LiteralPath $stateFile | ConvertFrom-Json; $state.namesrv = [int]$saved.namesrv; $state.broker = [int]$saved.broker }
function Test-Owned([int]$ProcessNumber, [string]$ClassName) {
    if ($ProcessNumber -le 0) { return $false }
    $entry = Get-CimInstance Win32_Process -Filter "ProcessId=$ProcessNumber" -ErrorAction SilentlyContinue
    if ($null -eq $entry -or $entry.ExecutablePath -ine (Get-Item -LiteralPath $java).FullName) { return $false }
    $command = $entry.CommandLine.Replace('\','/')
    $expectedHome = [regex]::Escape($runtime.Replace('\','/'))
    $homeMatches = $command -match ('(?:^|[\s"])-Drocketmq\.home\.dir=' + $expectedHome + '(?:[\s"]|$)')
    return ($homeMatches -and $command.Contains($ClassName))
}
function Stop-Owned([string]$Role, [string]$ClassName) {
    if (Test-Owned $state[$Role] $ClassName) { Stop-Process -Id $state[$Role] -Force; Wait-Process -Id $state[$Role] -Timeout 10 -ErrorAction SilentlyContinue }
    $state[$Role] = 0
}
function Save-State { $state | ConvertTo-Json | Set-Content -LiteralPath $stateFile -Encoding UTF8 }
function Wait-Port([int]$PortNumber) {
    for ($index=0; $index -lt 80; $index++) {
        $client = [Net.Sockets.TcpClient]::new()
        try { $client.Connect('127.0.0.1',$PortNumber); return } catch { Start-Sleep -Milliseconds 250 } finally { $client.Dispose() }
    }
    throw "RocketMQ端口$PortNumber未就绪，请检查.local/rocketmq-runtime中的日志"
}
function Start-Role([string]$Role,[string]$ClassName,[string]$ConfigFile,[int]$PortNumber) {
    if (Test-Owned $state[$Role] $ClassName) { return }
    $probe = [Net.Sockets.TcpClient]::new()
    $occupied = $false
    try { $probe.Connect('127.0.0.1',$PortNumber); $occupied = $true } catch {} finally { $probe.Dispose() }
    if ($occupied) { throw "端口$PortNumber已被其他进程使用，未启动或终止该进程" }
    $memory = if ($Role -eq 'broker') { '512m' } else { '192m' }
    $arguments = @('-Xms128m',"-Xmx$memory",'-XX:MaxDirectMemorySize=128m','--add-opens=java.base/java.nio=ALL-UNNAMED','--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',"-Drocketmq.home.dir=$runtime","-Duser.home=$runtime",'-cp',('"' + $lib + '"'),$ClassName,'-c',('"' + $ConfigFile + '"'))
    $started = Start-Process -FilePath $java -ArgumentList $arguments -PassThru -WindowStyle Hidden -RedirectStandardOutput (Join-Path $runtime "$Role.out.log") -RedirectStandardError (Join-Path $runtime "$Role.err.log")
    $state[$Role] = $started.Id
    Save-State
    Wait-Port $PortNumber
}
if ($Action -eq 'status') {
    Write-Output ([pscustomobject]@{ namesrvRunning=(Test-Owned $state.namesrv 'org.apache.rocketmq.namesrv.NamesrvStartup'); brokerRunning=(Test-Owned $state.broker 'org.apache.rocketmq.broker.BrokerStartup'); namesrv='127.0.0.1:19876'; broker='127.0.0.1:20911' }); return
}
if ($Action -eq 'stop' -or $Action -eq 'broker-stop') {
    Stop-Owned 'broker' 'org.apache.rocketmq.broker.BrokerStartup'
    if ($Action -eq 'stop') { Stop-Owned 'namesrv' 'org.apache.rocketmq.namesrv.NamesrvStartup' }
    Save-State
    Write-Output '本项目指定RocketMQ进程已停止。'; return
}
$conf = Join-Path $runtime 'conf'
New-Item -ItemType Directory -Path $conf -Force | Out-Null
$namesrvConf = Join-Path $conf 'namesrv.properties'
$brokerConf = Join-Path $conf 'broker.properties'
$store = (Join-Path $runtime 'store').Replace('\','/')
[IO.File]::WriteAllText($namesrvConf, "listenPort=19876
bindAddress=127.0.0.1
")
[IO.File]::WriteAllText($brokerConf, "brokerClusterName=OnCallLocal
brokerName=oncall-local-broker
brokerId=0
listenPort=20911
bindAddress=127.0.0.1
brokerIP1=127.0.0.1
brokerIP2=127.0.0.1
namesrvAddr=127.0.0.1:19876
brokerRole=ASYNC_MASTER
flushDiskType=SYNC_FLUSH
autoCreateTopicEnable=false
storePathRootDir=$store
storePathCommitLog=$store/commitlog
mappedFileSizeCommitLog=16777216
mappedFileSizeConsumeQueue=300000
diskMaxUsedSpaceRatio=98
")
Start-Role 'namesrv' 'org.apache.rocketmq.namesrv.NamesrvStartup' $namesrvConf 19876
Start-Role 'broker' 'org.apache.rocketmq.broker.BrokerStartup' $brokerConf 20911
foreach ($topic in @('oncall-alert-event', $TicketTopic) | Select-Object -Unique) {
    & $java --add-opens=java.base/java.nio=ALL-UNNAMED --add-opens=java.base/sun.nio.ch=ALL-UNNAMED "-Drocketmq.home.dir=$runtime" "-Duser.home=$runtime" -cp $lib org.apache.rocketmq.tools.command.MQAdminStartup updateTopic -n '127.0.0.1:19876' -b '127.0.0.1:20911' -t $topic -r 4 -w 4
    if ($LASTEXITCODE -ne 0) { throw "RocketMQ Topic $topic 配置失败，请检查 Broker 日志" }
}
Save-State
Write-Output "本地 RocketMQ 已启动，Topic oncall-alert-event、$TicketTopic 已配置。"

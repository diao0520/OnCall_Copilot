param(
  [ValidateSet('webhook','sse')] [string]$Phase = 'webhook',
  [Parameter(Mandatory)] [string]$Output,
  [ValidatePattern('^oncall_capacity_[a-z0-9_]+$')] [string]$Database = 'oncall_capacity_20261121',
  [ValidatePattern('^[a-z0-9-]{1,24}$')] [string]$RunId = '20261121',
  [int]$Port = 18130,
  [int]$RequestsPerMinute = 1500,
  [string]$Rates = '10',
  [int]$SampleSeconds = 20,
  [int]$WarmupSeconds = 5,
  [int]$DrainSeconds = 45,
  [int]$OutboxDelayMs = 500,
  [switch]$SampleStages,
  [switch]$SampleOutboxRounds,
  [switch]$SampleMqDelivery,
  [switch]$RecordJvm,
  [ValidateRange(1,32)] [int]$ConsumeThreadsMin = 1,
  [ValidateRange(1,32)] [int]$ConsumeThreadsMax = 4,
  [ValidatePattern('^\.build-[a-z0-9-]+$')] [string]$BuildDirectory = '.build-capacity',
  [string]$JavaHome = 'D:/Java/jdk-21.0.12',
  [string]$Mysql = 'D:/data/ServBay/packages/mysql/8.0/bin/mysql.exe',
  [string]$MysqlUser = 'root',
  [int]$MysqlPort = 13328,
  [ValidatePattern('^127\.0\.0\.1:\d+$')] [string]$NameServer = '127.0.0.1:19876',
  [ValidatePattern('^127\.0\.0\.1:\d+$')] [string]$BrokerAddress = '127.0.0.1:20911'
)
$ErrorActionPreference = 'Stop'
if ($ConsumeThreadsMin -gt $ConsumeThreadsMax) { throw '消费线程最小值不能大于最大值' }
Set-Location (Split-Path -Parent $PSScriptRoot)
if (Test-Path -LiteralPath $Output) { throw "验收目录已存在：$Output" }
if (netstat -ano | Select-String (':'+$Port+'\s+.*LISTENING')) { throw '验收应用端口已占用' }
$jar = (Resolve-Path "alert-service/$BuildDirectory/alert-service-0.1.0-SNAPSHOT-exec.jar").Path
$testClasses = (Resolve-Path "alert-service/$BuildDirectory/test-classes").Path
if (!(Test-Path (Join-Path $testClasses 'io/oncall/alert/capacity/CapacitySenderConfiguration.class'))) {
  throw '请先构建 JAR 与测试通知替身'
}
New-Item -ItemType Directory -Path $Output | Out-Null
$outputPath = (Resolve-Path -LiteralPath $Output).Path
Get-ChildItem Env: | Where-Object Name -Match '^(ONCALL_|SPRING_|SERVER_|MANAGEMENT_)' |
  ForEach-Object { Remove-Item -LiteralPath ('Env:' + $_.Name) }
$env:CAP_DB_NAME = $Database
$env:CAP_MYSQL_EXE = $Mysql
$env:CAP_MYSQL_PORT = "$MysqlPort"
$env:CAP_MYSQL_USER = $MysqlUser
$env:CAP_MYSQL_PASSWORD = "$env:CAPACITY_DB_PASSWORD"
$env:CAP_BASE = "http://127.0.0.1:$Port"
$env:CAP_SOURCE = "capacity-$RunId"
$env:CAP_OUTPUT = $outputPath
$env:CAP_RATES = $Rates
$env:CAP_SAMPLE_SECONDS = "$SampleSeconds"
$env:CAP_WARMUP_SECONDS = "$WarmupSeconds"
$env:CAP_DRAIN_SECONDS = "$DrainSeconds"
$env:CAP_REQUESTS_PER_MINUTE = "$RequestsPerMinute"
$env:CAP_BROKER_VERSION = '5.5.1'
$env:CAP_TOPIC = "oncall-capacity-$RunId"
$env:CAP_GROUP = "$env:CAP_TOPIC-consumer"
$mqHome = (Resolve-Path '.local/rocketmq-runtime').Path.Replace('\','/')
$mqJava = 'D:/Java/ms-17.0.19/bin/java.exe'
$adminArgs = @('--add-opens=java.base/java.nio=ALL-UNNAMED','--add-opens=java.base/sun.nio.ch=ALL-UNNAMED',
  "-Drocketmq.home.dir=$mqHome","-Duser.home=$mqHome",'-cp',"$mqHome/lib/*",'org.apache.rocketmq.tools.command.MQAdminStartup')
& $mqJava @adminArgs updateTopic -n $NameServer -b $BrokerAddress -t $env:CAP_TOPIC -r 4 -w 4 *> (Join-Path $outputPath 'broker-topic.log')
if ($LASTEXITCODE -ne 0 -or !(Select-String -LiteralPath (Join-Path $outputPath 'broker-topic.log') -Pattern 'success')) {
  throw '专用 RocketMQ Topic 创建失败'
}
$env:CAP_BUILD = (git rev-parse --short HEAD) + '+working-tree;sha256=' + (Get-FileHash -LiteralPath $jar).Hash
$env:CAP_SECRET = [guid]::NewGuid().ToString('N') + [guid]::NewGuid().ToString('N')
$env:CAP_ADMIN_PASSWORD = [guid]::NewGuid().ToString('N')
$env:ONCALL_WEBHOOK_SECRET = $env:CAP_SECRET
$env:ONCALL_ADMIN_PASSWORD = $env:CAP_ADMIN_PASSWORD
$env:ONCALL_OPERATOR_PASSWORD = [guid]::NewGuid().ToString('N')
$env:SPRING_PROFILES_ACTIVE = 'mysql,capacity'
$env:ONCALL_DB_URL = "jdbc:mysql://127.0.0.1:$MysqlPort/${Database}?connectionTimeZone=UTC"
$env:ONCALL_DB_USER = $MysqlUser
$env:ONCALL_DB_PASSWORD = $env:CAP_MYSQL_PASSWORD
$env:SERVER_PORT = "$Port"
$env:SERVER_ADDRESS = '127.0.0.1'
$env:ONCALL_MESSAGING_MODE = 'rocketmq'
$env:ONCALL_MQ_NAMESRV = $NameServer
$env:ONCALL_MQ_TOPIC = $env:CAP_TOPIC
$env:ONCALL_MQ_CONSUMER_GROUP = $env:CAP_GROUP
$env:ONCALL_REQUESTS_PER_MINUTE = "$RequestsPerMinute"
$env:ONCALL_NOTIFICATION_ENABLED = 'true'
$env:ONCALL_WECOM_WEBHOOK = 'https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=capacity-test-sink-only'
$env:MANAGEMENT_ENDPOINTS_WEB_EXPOSURE_INCLUDE = 'health,metrics'
$env:ONCALL_LLM_ENABLED = 'false'
$env:ONCALL_DIAGNOSIS_WORKER_ENABLED = if ($Phase -eq 'sse') { 'true' } else { 'false' }
$env:SSE_BASE_URL = $env:CAP_BASE
$env:SSE_ADMIN_PASSWORD = $env:CAP_ADMIN_PASSWORD
$env:SSE_MYSQL_DATABASE = $Database
$env:SSE_MYSQL_USER = $MysqlUser
$env:SSE_MYSQL_PASSWORD = $env:CAP_MYSQL_PASSWORD
$env:SSE_MYSQL_PORT = "$MysqlPort"
$env:SSE_MYSQL_BIN = $Mysql
$env:SSE_RESULT = Join-Path $outputPath 'sse.json'
@{
  phase=$Phase; startedAt=[datetime]::UtcNow.ToString('o'); build=$env:CAP_BUILD;
  appProfile=$env:SPRING_PROFILES_ACTIVE; brokerVersion=$env:CAP_BROKER_VERSION; nameserver=$NameServer;
  requestsPerMinute=$RequestsPerMinute; topic=$env:CAP_TOPIC; consumerGroup=$env:CAP_GROUP;
  applicationJvm='-Xms256m -Xmx1024m'; dependencyMode='real MySQL + RocketMQ, in-JVM test notification sender';
  diagnosisWorker=$env:ONCALL_DIAGNOSIS_WORKER_ENABLED; model='disabled'; outboxDelayMs=$OutboxDelayMs; sampleStages=[bool]$SampleStages;
  consumeThreadsMin=$ConsumeThreadsMin; consumeThreadsMax=$ConsumeThreadsMax;
  sampleOutboxRounds=[bool]$SampleOutboxRounds;
  sampleMqDelivery=[bool]$SampleMqDelivery;
  appBind=$env:CAP_BASE; placement='same Windows host / loopback'; sampleSeconds=$SampleSeconds; warmupSeconds=$WarmupSeconds;
} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $outputPath 'environment.json') -Encoding utf8
$jvmOptions = @('-Xms256m','-Xmx1024m')
if ($RecordJvm) {
  $jvmOptions += '-XX:StartFlightRecording=settings=profile,dumponexit=false'
  $env:LOGGING_PATTERN_CONSOLE = '%d{ISO8601} %-5level [%X{requestId}] [%thread] %logger{36} - %msg%n'
}
$app = Start-Process -FilePath (Join-Path $JavaHome 'bin/java.exe') -ArgumentList ($jvmOptions + @(
  ('-Doncall.capacity.webhook=' + "$($env:CAP_WEBHOOK_TRACE -eq '1')".ToLowerInvariant()),
  ('-Doncall.capacity.stages=' + "$([bool]$SampleStages)".ToLowerInvariant()),
  ('-Doncall.capacity.outbox-rounds=' + "$([bool]$SampleOutboxRounds)".ToLowerInvariant()),
  ('-Doncall.capacity.mq-delivery=' + "$([bool]$SampleMqDelivery)".ToLowerInvariant()),
  ('-Dloader.path="' + $testClasses + '"'),'-cp',('"' + $jar + '"'),
  'org.springframework.boot.loader.launch.PropertiesLauncher',"--oncall.worker-delay-ms=$OutboxDelayMs",
  "--oncall.messaging.consume-threads-min=$ConsumeThreadsMin","--oncall.messaging.consume-threads-max=$ConsumeThreadsMax")) -WindowStyle Hidden -PassThru `
  -RedirectStandardOutput (Join-Path $outputPath 'app.stdout.log') `
  -RedirectStandardError (Join-Path $outputPath 'app.stderr.log')
try {
  $env:CAP_APP_PID = "$($app.Id)"
  $env:SSE_APP_PID = $env:CAP_APP_PID
  $healthy = $false
  for ($attempt = 0; $attempt -lt 90; $attempt++) {
    if ($app.HasExited) { throw '容量验收应用启动失败，查看应用日志' }
    try {
      $health = Invoke-RestMethod -Uri "$env:CAP_BASE/actuator/health" -TimeoutSec 1
      if ($health.status -eq 'UP') { $healthy = $true; break }
    } catch {}
    Start-Sleep -Seconds 1
  }
  if (!$healthy) { throw '容量验收应用未就绪' }
  @{ healthUpAt=[datetime]::UtcNow.ToString('o'); appPid=$app.Id; warmupSeconds=$WarmupSeconds;
     publishSlots=12; diagnostics=($env:CAP_DIAGNOSTICS -eq '1') } |
    ConvertTo-Json | Set-Content -LiteralPath (Join-Path $outputPath 'readiness.json') -Encoding utf8
  node ("scripts/capacity-$Phase.mjs")
  if ($LASTEXITCODE -ne 0) { throw "容量脚本退出码 $LASTEXITCODE" }
} finally {
  if (!$app.HasExited) {
    if ($RecordJvm) {
      & (Join-Path $JavaHome 'bin/jcmd.exe') $app.Id JFR.dump ("filename=" + (Join-Path $outputPath 'app.jfr')) *> (Join-Path $outputPath 'jfr-dump.log')
    }
    Stop-Process -InputObject $app
  }
}

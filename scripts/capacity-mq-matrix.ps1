param(
  [Parameter(Mandatory)] [string]$Output,
  [Parameter(Mandatory)] [ValidatePattern('^[a-z0-9]{1,10}$')] [string]$RunId,
  [string]$Mysql = 'D:/data/ServBay/packages/mysql/8.0/bin/mysql.exe',
  [int]$MysqlPort = 13328,
  [string]$MysqlUser = 'root',
  [string]$BuildDirectory = '.build-capacity-r3'
)
$ErrorActionPreference = 'Stop'
if (Test-Path -LiteralPath $Output) { throw '请选择新输出目录和新运行标识' }
$launcher = Join-Path $PSScriptRoot 'capacity-run.ps1'
$env:MYSQL_PWD = "$env:CAPACITY_DB_PASSWORD"
foreach ($round in 'base1','two1','four1','four2','two2','base2') {
  $minimum = 1
  $maximum = 4
  if ($round.StartsWith('two')) { $minimum = 2; $maximum = 2 }
  if ($round.StartsWith('four')) { $minimum = 4 }
  $database = "oncall_capacity_${RunId}_$round"
  & $Mysql --no-defaults --host=127.0.0.1 "--port=$MysqlPort" "--user=$MysqlUser" --execute "CREATE DATABASE $database CHARACTER SET utf8mb4 COLLATE utf8mb4_bin"
  if ($LASTEXITCODE -ne 0) { throw "创建隔离库失败：$database" }
  pwsh -NoProfile -ExecutionPolicy Bypass -File $launcher -BuildDirectory $BuildDirectory -SampleStages `
    -Output (Join-Path $Output $round) -Database $database -RunId "$RunId$round" `
    -Mysql $Mysql -MysqlPort $MysqlPort -MysqlUser $MysqlUser `
    -Rates '10,100' -RequestsPerMinute 60000 -ConsumeThreadsMin $minimum -ConsumeThreadsMax $maximum
  if ($LASTEXITCODE -ne 0) { throw "容量运行失败：$round" }
}

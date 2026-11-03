param([ValidateSet('local','mysql')] [string]$Profile = 'local')
$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'load-env.ps1')
if ($Profile -eq 'local') { $env:ONCALL_MESSAGING_MODE = 'local' }
if ($Profile -eq 'mysql') {
    foreach ($name in @('ONCALL_DB_USER','ONCALL_DB_PASSWORD')) {
        if (-not [Environment]::GetEnvironmentVariable($name)) { throw "缺少MySQL配置: $name；请先运行node scripts/setup-mysql.mjs" }
    }
}
foreach ($name in @('ONCALL_WEBHOOK_SECRET','ONCALL_ADMIN_PASSWORD','ONCALL_OPERATOR_PASSWORD')) {
    if (-not [Environment]::GetEnvironmentVariable($name)) { throw "缺少环境变量: $name" }
}
Push-Location $projectRoot
try {
    & mvn -q '-Doncall.build.directory=.build-dev' -pl alert-service -am package -DskipTests
    if ($LASTEXITCODE -ne 0) { throw '后端构建失败' }
    $javaCommand = if ($env:JAVA_HOME) { Join-Path $env:JAVA_HOME 'bin/java.exe' } else { 'java' }
    & $javaCommand -jar 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar' "--spring.profiles.active=$Profile"
    if ($LASTEXITCODE -ne 0) { throw '后端服务启动或运行失败' }
} finally { Pop-Location }

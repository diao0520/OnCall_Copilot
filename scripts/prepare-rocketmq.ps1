$ErrorActionPreference = 'Stop'
$projectRoot = Split-Path -Parent $PSScriptRoot
$runtime = Join-Path $projectRoot '.local/rocketmq-runtime'
New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$pom = '<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion><groupId>io.oncall.local</groupId><artifactId>rocketmq-local-runtime</artifactId><version>1</version><dependencies><dependency><groupId>org.apache.rocketmq</groupId><artifactId>rocketmq-namesrv</artifactId><version>5.5.1</version></dependency><dependency><groupId>org.apache.rocketmq</groupId><artifactId>rocketmq-broker</artifactId><version>5.5.1</version></dependency><dependency><groupId>org.apache.rocketmq</groupId><artifactId>rocketmq-tools</artifactId><version>5.5.1</version></dependency></dependencies></project>'
$pomPath = Join-Path $runtime 'pom.xml'
[IO.File]::WriteAllText($pomPath, $pom)
$lib = Join-Path $runtime 'lib'
& mvn -q -f $pomPath dependency:copy-dependencies "-DoutputDirectory=$lib" '-DincludeScope=runtime'
if ($LASTEXITCODE -ne 0) { throw '本地RocketMQ运行依赖准备失败' }
Write-Output 'RocketMQ5.5.1本地运行依赖已由Maven准备完成。'

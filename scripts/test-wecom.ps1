#Requires -Version 7.4
param([switch]$Send,[switch]$Build,[string]$JavaHome='',[string]$ReportPath='')
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
. (Join-Path $PSScriptRoot 'load-env.ps1')
if([string]::IsNullOrWhiteSpace($ReportPath)){$ReportPath=Join-Path $projectRoot 'docs/verification/wecom-probe.json'}
$resolvedReport=[IO.Path]::GetFullPath($(if([IO.Path]::IsPathRooted($ReportPath)){$ReportPath}else{Join-Path $projectRoot $ReportPath}))
$rootPrefix=[IO.Path]::GetFullPath($projectRoot).TrimEnd('\','/')+[IO.Path]::DirectorySeparatorChar
if(-not$resolvedReport.StartsWith($rootPrefix,[StringComparison]::OrdinalIgnoreCase)-or[IO.Path]::GetExtension($resolvedReport)-ne'.json'){throw '测试报告必须为项目内JSON文件；未启动发送。'}
$directory=Split-Path -Parent $resolvedReport
New-Item -ItemType Directory -Path $directory -Force|Out-Null
$jar=Join-Path $projectRoot 'alert-service/.build-dev/alert-service-0.1.0-SNAPSHOT-exec.jar'
if([string]::IsNullOrWhiteSpace($JavaHome)){
    $JavaHome=if(Test-Path -LiteralPath 'D:/Java/jdk-21.0.12/bin/java.exe'){'D:/Java/jdk-21.0.12'}else{$env:JAVA_HOME}
}
$java=if([string]::IsNullOrWhiteSpace($JavaHome)){(Get-Command java -ErrorAction Stop).Source}else{Join-Path $JavaHome 'bin/java.exe'}
if(-not(Test-Path -LiteralPath $java -PathType Leaf)){throw '未找到Java，请通过-JavaHome指定本机JDK21目录。'}
if($Build){
    $previousJava=$env:JAVA_HOME
    try {
        if(-not[string]::IsNullOrWhiteSpace($JavaHome)){$env:JAVA_HOME=$JavaHome}
        Push-Location $projectRoot
        try { & mvn -q '-Doncall.build.directory=.build-dev' -pl alert-service -am package -DskipTests; if($LASTEXITCODE-ne0){throw '通知测试包构建失败'} }
        finally {Pop-Location}
    } finally {$env:JAVA_HOME=$previousJava}
}
if(-not(Test-Path -LiteralPath $jar -PathType Leaf)){throw '缺少应用包，请先运行 ./scripts/test-wecom.ps1 -Build（不会发送）。'}
$archive=[IO.Compression.ZipFile]::OpenRead($jar)
try { if($null-eq$archive.GetEntry('BOOT-INF/classes/io/oncall/alert/notification/WeComProbe.class')){throw '应用包尚未包含单条测试工具，请先运行 ./scripts/test-wecom.ps1 -Build。'} }
finally {$archive.Dispose()}
$info=[Diagnostics.ProcessStartInfo]::new()
$info.FileName=$java
$info.WorkingDirectory=$projectRoot
foreach($argument in @('-Dfile.encoding=UTF-8','-Dloader.main=io.oncall.alert.notification.WeComProbe','-cp',$jar,'org.springframework.boot.loader.launch.PropertiesLauncher',$(if($Send){'--send'}else{'--check'}))){$info.ArgumentList.Add($argument)}
$info.UseShellExecute=$false
$info.CreateNoWindow=$true
$info.RedirectStandardOutput=$true
$info.RedirectStandardError=$true
function New-SafeProbeFailure([string]$Code) {
    [pscustomobject]@{testId=[Guid]::NewGuid().ToString();checkedAt=[DateTime]::UtcNow.ToString('o');status=if($Send){'DELIVERY_UNCERTAIN'}else{'LOCAL_CHECK_FAILED'};code=$Code;attempted=[bool]$Send;delivered=$false}
}
$process=$null
try {$process=[Diagnostics.Process]::Start($info)} catch {$result=New-SafeProbeFailure 'PROBE_PROCESS_START_FAILED'}
if($null-ne$process){try {
    $stdout=$process.StandardOutput.ReadToEndAsync()
    $stderr=$process.StandardError.ReadToEndAsync()
    if(-not$process.WaitForExit(20000)){
        $process.Kill();$process.WaitForExit()
        $result=[pscustomobject]@{testId=[Guid]::NewGuid().ToString();checkedAt=[DateTime]::UtcNow.ToString('o');status=if($Send){'DELIVERY_UNCERTAIN'}else{'LOCAL_CHECK_FAILED'};code='TEST_PROCESS_TIMEOUT';attempted=[bool]$Send;delivered=$false}
    } else {
        $raw=$stdout.GetAwaiter().GetResult()
        $null=$stderr.GetAwaiter().GetResult()
        try {$result=$raw|ConvertFrom-Json -ErrorAction Stop}
        catch {$result=New-SafeProbeFailure 'INVALID_PROBE_RESPONSE'}
        if($result.status-notin@('CONFIGURATION_MISSING','CONFIGURATION_INVALID','READY','SENT','RETRYABLE_FAILURE','DELIVERY_UNCERTAIN','INVALID_ARGUMENTS','LOCAL_CHECK_FAILED')){$result=New-SafeProbeFailure 'UNKNOWN_PROBE_STATUS'}
        if($result.attempted-isnot[bool]-or$result.delivered-isnot[bool]-or$result.code-notmatch'^[A-Z0-9_]{1,60}$'){$result=New-SafeProbeFailure 'INVALID_PROBE_RESPONSE'}
        if(($result.status-eq'SENT'-and(-not$Send-or-not$result.attempted-or-not$result.delivered))-or($result.status-in@('SENT','READY')-and$process.ExitCode-ne0)){$result=New-SafeProbeFailure 'PROBE_STATUS_MISMATCH'}
    }
} finally {$process.Dispose()}}
$report=[ordered]@{testId=$result.testId;checkedAt=$result.checkedAt;mode=if($Send){'SEND_ONCE'}else{'CHECK_ONLY'};status=$result.status;code=$result.code;attempted=$result.attempted;delivered=$result.delivered;usesProjectWeComSender=$true;formalQueueStarted=$false;automaticRetry=$false}
$report|ConvertTo-Json|Set-Content -LiteralPath $resolvedReport -Encoding utf8
switch($result.status){
    'CONFIGURATION_MISSING' {Write-Output '尚未配置机器人地址。请在项目.env设置ONCALL_WECOM_WEBHOOK，然后运行 ./scripts/test-wecom.ps1 -Send。未发送任何消息。'}
    'CONFIGURATION_INVALID' {Write-Output '机器人地址格式不合法，请填写企业微信官方完整Webhook地址。未发送任何消息。'}
    'READY' {Write-Output '机器人地址格式校验通过。本次仅检查，未发送消息；运行 ./scripts/test-wecom.ps1 -Send 可发送单条测试。'}
    'SENT' {Write-Output "企业微信接口返回成功；请到目标群确认测试消息。测试编号：$($result.testId)"}
    'DELIVERY_UNCERTAIN' {Write-Output '本次未收到可靠成功回执，送达状态不确定。请先查看目标群，未自动重试。'}
    'RETRYABLE_FAILURE' {Write-Output "企业微信明确未确认成功，错误码：$($result.code)。本工具未自动重试。"}
    default {Write-Output '本机测试未完成，请核查测试结果记录。'}
}
Write-Output '正式通知开关未修改，历史通知队列未启动。'
if($result.status-notin@('READY','SENT')){throw "企业微信测试尚未完成：$($result.status)"}
#Requires -Version 7.4
param([switch]$InstallDocker)
$ErrorActionPreference='Stop'
if($InstallDocker){& (Join-Path $PSScriptRoot 'install-docker-desktop.ps1')}
$docker=Get-Command docker -ErrorAction SilentlyContinue
$dockerPath=if($null -ne $docker){$docker.Source}else{'C:/Program Files/Docker/Docker/resources/bin/docker.exe'}
if(-not(Test-Path -LiteralPath $dockerPath -PathType Leaf)){throw '未找到 Docker，请先安装 Docker Desktop。'}
$info=[Diagnostics.ProcessStartInfo]::new()
$info.FileName=$dockerPath
foreach($argument in @('info','--format','{{.OSType}}')){$info.ArgumentList.Add($argument)}
$info.UseShellExecute=$false
$info.CreateNoWindow=$true
$info.RedirectStandardOutput=$true
$info.RedirectStandardError=$true
$process=[Diagnostics.Process]::Start($info)
try {
    $stdout=$process.StandardOutput.ReadToEndAsync()
    $stderr=$process.StandardError.ReadToEndAsync()
    if(-not $process.WaitForExit(20000)){
        $process.Kill()
        $process.WaitForExit()
        throw 'Docker 引擎检查超时，请先打开 Docker Desktop 并确认 Linux 引擎就绪。'
    }
    $output=$stdout.GetAwaiter().GetResult().Trim()
    $null=$stderr.GetAwaiter().GetResult()
    if($process.ExitCode -ne 0 -or $output -ne 'linux'){
        throw 'Docker Linux 引擎尚未就绪。请检查 Docker Desktop；若显示 HCS_E_HYPERV_NOT_INSTALLED，检查系统虚拟化功能和待重启状态。wsl --status 成功并不代表容器可运行。'
    }
} finally {$process.Dispose()}
& (Join-Path $PSScriptRoot 'setup-local-models.ps1')
& (Join-Path $PSScriptRoot 'verify-local-models.ps1')
& (Join-Path $PSScriptRoot 'milvus-local.ps1') -Action prepare
& (Join-Path $PSScriptRoot 'milvus-local.ps1') -Action start
Write-Output '本地模型及 Milvus 已分别通过服务健康检查；接下来应执行应用级索引/检索验收，健康检查不等于业务验收。'
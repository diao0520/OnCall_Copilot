#Requires -Version 7.4
param([ValidateSet('prepare','start','stop','status')] [string]$Action='status')
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$runtime=Join-Path $projectRoot '.local/model-deployment/milvus'
New-Item -ItemType Directory -Path $runtime -Force | Out-Null
$config=Join-Path $runtime 'compose.yaml'
if($Action -eq 'prepare') {
 $release=Invoke-RestMethod -Uri 'https://api.github.com/repos/milvus-io/milvus/releases/tags/v2.6.14' -Headers @{'User-Agent'='OnCall-Copilot-Setup'} -TimeoutSec 30
 $asset=@($release.assets|Where-Object name -EQ 'milvus-standalone-docker-compose.yml')
 if($release.tag_name -ne 'v2.6.14' -or $asset.Count -ne 1 -or $asset[0].digest -notmatch '^sha256:[a-f0-9]{64}$') {throw '无法验证Milvus官方Standalone配置'}
 $original=Join-Path $runtime 'official-compose.yaml'
 Invoke-WebRequest -Uri $asset[0].browser_download_url -OutFile $original -TimeoutSec 60
 if('sha256:'+(Get-FileHash -LiteralPath $original -Algorithm SHA256).Hash.ToLowerInvariant() -ne $asset[0].digest) {throw 'Milvus官方配置SHA256不匹配'}
 $text=Get-Content -Raw -LiteralPath $original
 $text=$text.Replace('"19530:19530"','"127.0.0.1:19530:19530"').Replace('"9091:9091"','"127.0.0.1:19091:9091"').Replace('"9001:9001"','"127.0.0.1:19001:9001"').Replace('"9000:9000"','"127.0.0.1:19000:9000"')
 $text=$text.Replace('container_name: milvus-etcd','container_name: oncall-milvus-etcd').Replace('container_name: milvus-minio','container_name: oncall-milvus-minio').Replace('container_name: milvus-standalone','container_name: oncall-milvus-standalone').Replace('name: milvus','name: oncall-milvus')
 $volumeRoot=($runtime.Replace('\','/'))
 $text=$text.Replace('${DOCKER_VOLUME_DIRECTORY:-.}', $volumeRoot)
 $text=$text.Replace('minio/minio:RELEASE.2024-12-18T13-15-44Z','oncall-minio:20241218-official-binary')
 [IO.File]::WriteAllText($config,$text)
 @{version=$release.tag_name;source=$asset[0].browser_download_url;officialDigest=$asset[0].digest;preparedAt=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json|Set-Content -LiteralPath (Join-Path $runtime 'release.json')
 Write-Output 'Milvus2.6.14官方Standalone配置已核验，端口仅绑定本机，已隔离容器名称。';return
}
$docker=Get-Command docker -ErrorAction SilentlyContinue
if($null -eq $docker) { $installed='C:/Program Files/Docker/Docker/resources/bin/docker.exe';if(Test-Path -LiteralPath $installed){$dockerPath=$installed}else{throw 'Milvus需要可运行的Linux容器环境；请先完成WSL2/虚拟机平台并安装Docker Desktop，必要时重启。配置已保留，可稍后继续。'} }else{$dockerPath=$docker.Source}
& $dockerPath info --format '{{.OSType}}'
if($LASTEXITCODE -ne 0) {throw 'Docker引擎尚未就绪；请启动Docker Desktop的WSL2 Linux后端'}
if(-not(Test-Path -LiteralPath $config)){throw '请先执行milvus-local.ps1 -Action prepare'}
if($Action -eq 'start') {
 $null=& $dockerPath image inspect milvusdb/milvus:v2.6.14 2>$null
 if($LASTEXITCODE -ne 0){
  & $dockerPath pull milvusdb/milvus:v2.6.14
  if($LASTEXITCODE -ne 0){throw 'Milvus 官方镜像拉取失败'}
 }
 & (Join-Path $PSScriptRoot 'prepare-minio-local.ps1')
 $active=[IO.File]::ReadAllText($config).Replace('minio/minio:RELEASE.2024-12-18T13-15-44Z','oncall-minio:20241218-official-binary')
 [IO.File]::WriteAllText($config,$active,[Text.UTF8Encoding]::new($false))
 & $dockerPath compose -p oncall-milvus -f $config up -d;if($LASTEXITCODE-ne0){throw 'Milvus启动失败，未宣称部署完成'};for($i=0;$i-lt120;$i++){try{$health=Invoke-WebRequest 'http://127.0.0.1:19091/healthz' -TimeoutSec 2;if($health.StatusCode-eq200){Write-Output 'Milvus本机健康检查通过。';return}}catch{};Start-Sleep -Seconds 2};throw 'Milvus未在等待期限内健康，请检查容器日志' }
if($Action -eq 'stop') { & $dockerPath compose -p oncall-milvus -f $config stop;return }
& $dockerPath compose -p oncall-milvus -f $config ps

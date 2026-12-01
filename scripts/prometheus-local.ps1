#Requires -Version 7.4
param([ValidateSet('prepare','start','stop','status')][string]$Action='status')
$ErrorActionPreference='Stop'
$root=Split-Path -Parent $PSScriptRoot
$runtime=Join-Path $root '.local/monitoring/prometheus'
$version='3.16.0'
$archiveName="prometheus-$version.windows-amd64.zip"
$expectedSha='89c03c2f24400fb58668440b6d7226f68564acda27d657e77acfbda42be32cb3'
$source="https://github.com/prometheus/prometheus/releases/download/v$version/$archiveName"
$archive=Join-Path $runtime $archiveName
$binaryRoot=Join-Path $runtime "prometheus-$version.windows-amd64"
$exe=Join-Path $binaryRoot 'prometheus.exe'
$promtool=Join-Path $binaryRoot 'promtool.exe'
$config=Join-Path $runtime 'prometheus.yml'
$data=Join-Path $runtime 'data'
$stateFile=Join-Path $runtime 'process.json'
$manifestFile=Join-Path $runtime 'release.json'
$endpoint='http://127.0.0.1:19090'
$state=$null
if(Test-Path -LiteralPath $stateFile){$state=Get-Content -Raw -LiteralPath $stateFile|ConvertFrom-Json}
function Get-Owned {
 if($null-eq$state){return $null}
 $entry=Get-Process -Id ([int]$state.processId) -ErrorAction SilentlyContinue
 if($null-eq$entry){return $null}
 try {
  if([IO.Path]::GetFullPath($entry.Path)-ine[IO.Path]::GetFullPath($exe)-or$entry.StartTime.ToUniversalTime().Ticks.ToString()-ne[string]$state.startTimeUtcTicks){return $null}
  $info=Get-CimInstance Win32_Process -Filter "ProcessId=$($entry.Id)"
  if(-not$info.CommandLine.Contains($config)-or-not$info.CommandLine.Contains('127.0.0.1:19090')){return $null}
  return $entry
 }catch{return $null}
}
function Verify-Binaries {
 if(-not(Test-Path -LiteralPath $manifestFile)){throw '缺少Prometheus校验清单，请先prepare'}
 $manifest=Get-Content -Raw -LiteralPath $manifestFile|ConvertFrom-Json
 if($manifest.version-ne$version-or$manifest.archiveSha256-ne$expectedSha){throw 'Prometheus版本校验清单不匹配'}
 foreach($item in @(@{path=$exe;sha=$manifest.executableSha256},@{path=$promtool;sha=$manifest.promtoolSha256})){
  if(-not(Test-Path -LiteralPath $item.path)-or(Get-FileHash -LiteralPath $item.path -Algorithm SHA256).Hash.ToLowerInvariant()-ne$item.sha){throw 'Prometheus已解压二进制校验失败，未启动'}
 }
}
$owned=Get-Owned
if($Action-eq'status'){
 $ready=$false
 try{$ready=(Invoke-WebRequest -Uri "$endpoint/-/ready" -TimeoutSec 2).StatusCode-eq200}catch{}
 [pscustomobject]@{projectOwned=($null-ne$owned);processId=if($owned){$owned.Id}else{$null};endpoint=$endpoint;ready=$ready;version=$version;scrapeTarget='127.0.0.1:18081';retention='2d/256MB'}
 return
}
if($Action-eq'stop'){
 if($null-eq$owned){Write-Output '没有本项目归属匹配的Prometheus进程';return}
 Stop-Process -Id $owned.Id -Force
 Wait-Process -Id $owned.Id -Timeout 15 -ErrorAction SilentlyContinue
 Write-Output '本项目Prometheus已停止，历史指标数据保留'
 return
}
if($Action-eq'prepare'){
 New-Item -ItemType Directory -Path $runtime -Force|Out-Null
 $partial=$archive+'.partial'
 if((Test-Path -LiteralPath $archive)-and(Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()-ne$expectedSha){
  if(Test-Path -LiteralPath $partial){throw '存在两个未通过校验的下载文件，请核查本地partial，未删除任何文件'}
  Move-Item -LiteralPath $archive -Destination $partial
 }
 if(-not(Test-Path -LiteralPath $archive)){
  & curl.exe --fail --location --silent --show-error --connect-timeout 15 --max-time 300 --continue-at - --output $partial $source
  if($LASTEXITCODE-ne0){throw '官方Prometheus下载未完成，partial保留；再次prepare将断点续传'}
  if((Get-FileHash -LiteralPath $partial -Algorithm SHA256).Hash.ToLowerInvariant()-ne$expectedSha){throw '官方Prometheus下载包SHA256不匹配，禁止解压；partial保留供核查'}
  Move-Item -LiteralPath $partial -Destination $archive
 }
 if((Get-FileHash -LiteralPath $archive -Algorithm SHA256).Hash.ToLowerInvariant()-ne$expectedSha){throw '官方Prometheus包SHA256不匹配，禁止解压'}
 if(Test-Path -LiteralPath $binaryRoot){Verify-Binaries;Write-Output 'Prometheus现有二进制SHA256复核通过';return}
 Add-Type -AssemblyName System.IO.Compression.FileSystem
 $zip=[IO.Compression.ZipFile]::OpenRead($archive)
 try {
  foreach($entry in $zip.Entries){
   $target=[IO.Path]::GetFullPath((Join-Path $runtime $entry.FullName))
   $allowed=[IO.Path]::GetFullPath($binaryRoot)+[IO.Path]::DirectorySeparatorChar
   if(-not($target.StartsWith($allowed,[StringComparison]::OrdinalIgnoreCase)-or$target-eq[IO.Path]::GetFullPath($binaryRoot))){throw '下载包路径超出指定版本目录'}
  }
 }finally{$zip.Dispose()}
 Expand-Archive -LiteralPath $archive -DestinationPath $runtime
 @{version=$version;source=$source;checksumSource='https://prometheus.io/download/';archiveSha256=$expectedSha;executableSha256=(Get-FileHash $exe -Algorithm SHA256).Hash.ToLowerInvariant();promtoolSha256=(Get-FileHash $promtool -Algorithm SHA256).Hash.ToLowerInvariant();preparedAt=[DateTime]::UtcNow.ToString('o')}|ConvertTo-Json|Set-Content -LiteralPath $manifestFile -Encoding utf8
 Verify-Binaries
 Write-Output '官方Prometheus下载包及本地二进制校验完成'
 return
}
if($null-ne$owned){Write-Output "本项目Prometheus已运行：$endpoint";return}
Verify-Binaries
$socket=[Net.Sockets.TcpListener]::new([Net.IPAddress]::Loopback,19090)
try{$socket.Start()}catch{throw '19090端口已被占用，未覆盖或停止现有服务'}finally{$socket.Stop()}
New-Item -ItemType Directory -Path $data -Force|Out-Null
$yaml=@'
global:
  scrape_interval: 5s
  scrape_timeout: 3s
  evaluation_interval: 5s
scrape_configs:
  - job_name: oncall-demo-service
    sample_limit: 100
    static_configs:
      - targets: ['127.0.0.1:18081']
'@
[IO.File]::WriteAllText($config,$yaml,[Text.UTF8Encoding]::new($false))
& $promtool check config $config
if($LASTEXITCODE-ne0){throw 'Prometheus配置校验失败'}
$args=@(('--config.file="'+$config+'"'),('--storage.tsdb.path="'+$data+'"'),'--web.listen-address=127.0.0.1:19090','--storage.tsdb.retention.time=2d','--storage.tsdb.retention.size=256MB','--query.timeout=5s','--query.max-concurrency=4','--query.max-samples=100000','--web.max-connections=32','--log.level=warn')
$started=Start-Process -FilePath $exe -ArgumentList $args -Environment @{GOMEMLIMIT='256MiB';GOMAXPROCS='2'} -WindowStyle Hidden -PassThru -RedirectStandardOutput (Join-Path $runtime 'stdout.log') -RedirectStandardError (Join-Path $runtime 'stderr.log')
$actual=Get-Process -Id $started.Id
$state=@{processId=$actual.Id;startTimeUtcTicks=$actual.StartTime.ToUniversalTime().Ticks.ToString();executable=$exe;endpoint=$endpoint;config=$config;version=$version}
$state|ConvertTo-Json|Set-Content -LiteralPath $stateFile -Encoding utf8
for($attempt=0;$attempt-lt60;$attempt++){
 if($null-eq(Get-Owned)){throw '本项目Prometheus提前退出，请检查本地日志'}
 try{if((Invoke-WebRequest -Uri "$endpoint/-/ready" -TimeoutSec 2).StatusCode-eq200){Write-Output "本项目Prometheus已就绪：$endpoint";return}}catch{}
 Start-Sleep -Milliseconds 500
}
throw 'Prometheus就绪检查超时，保留进程记录供核查'

#Requires -Version 7.4
# Official MinIO binary fallback for the retired upstream container image.
$ErrorActionPreference='Stop'
$projectRoot=Split-Path -Parent $PSScriptRoot
$context=Join-Path $projectRoot '.local/model-deployment/milvus/minio-image'
New-Item -ItemType Directory -Path $context -Force | Out-Null
$docker=Get-Command docker -ErrorAction SilentlyContinue
$dockerPath=if($null -ne $docker){$docker.Source}else{'C:/Program Files/Docker/Docker/resources/bin/docker.exe'}
if(-not(Test-Path -LiteralPath $dockerPath -PathType Leaf)){throw '未找到 Docker CLI'}
$image='oncall-minio:20241218-official-binary'
$pinnedSha256='88182336ab5793488f2caad54846056b330f0dcb5c488b60d52434beeebae3ca'
$null=& $dockerPath image inspect $image 2>$null
if($LASTEXITCODE -eq 0){
    $checksum=& $dockerPath run --rm --network none --read-only --cap-drop ALL --entrypoint /usr/bin/sha256sum $image /usr/local/bin/minio
    if($LASTEXITCODE -eq 0 -and (($checksum -join '').Trim() -split '\s+')[0] -eq $pinnedSha256){
        Write-Output '已验证并复用本地 MinIO 镜像，无需联网。'
        return
    }
    throw '已有本地 MinIO 镜像的二进制摘要不匹配，未自动覆盖'
}
$tag='RELEASE.2024-12-18T13-15-44Z'
$name='minio.linux-amd64.'+$tag
$binary=Join-Path $context $name
$release=Invoke-RestMethod -Uri "https://api.github.com/repos/minio/minio/releases/tags/$tag" -Headers @{'User-Agent'='OnCall-Copilot-Setup'} -TimeoutSec 30
if($release.tag_name -ne $tag){throw 'MinIO 官方发布版本不匹配'}
foreach($file in @($name,"$name.sha256sum")){
    $asset=@($release.assets | Where-Object name -EQ $file)
    if($asset.Count -ne 1){throw 'MinIO 官方发布资源不唯一'}
    $target=Join-Path $context $file
    if(-not(Test-Path -LiteralPath $target) -or (Get-Item -LiteralPath $target).Length -ne $asset[0].size){
        & curl.exe --location --fail --retry 2 --connect-timeout 20 --continue-at - --silent --show-error --output $target $asset[0].browser_download_url
        if($LASTEXITCODE -ne 0){throw 'MinIO 官方资源下载失败'}
    }
}
$expected=((Get-Content -Raw -LiteralPath "$binary.sha256sum").Trim() -split '\s+')[0]
$actual=(Get-FileHash -LiteralPath $binary -Algorithm SHA256).Hash.ToLowerInvariant()
if($expected -notmatch '^[a-f0-9]{64}$' -or $actual -ne $expected -or $actual -ne $pinnedSha256){throw 'MinIO 官方 SHA256 校验失败'}
$base=(& $dockerPath image inspect milvusdb/milvus:v2.6.14 --format '{{index .RepoDigests 0}}')
if($LASTEXITCODE -ne 0 -or $base -notmatch '^milvusdb/milvus@sha256:[a-f0-9]{64}$'){throw '请先拉取官方 milvusdb/milvus:v2.6.14 镜像'}
$dockerfile="FROM $base`nCOPY --chmod=0755 $name /usr/local/bin/minio`nENTRYPOINT []`n"
[IO.File]::WriteAllText((Join-Path $context 'Dockerfile'),$dockerfile,[Text.UTF8Encoding]::new($false))
[IO.File]::WriteAllText((Join-Path $context '.dockerignore'),"*`n!Dockerfile`n!$name`n",[Text.UTF8Encoding]::new($false))
& $dockerPath build --network=none --tag oncall-minio:20241218-official-binary $context
if($LASTEXITCODE -ne 0){throw '本地 MinIO 镜像构建失败'}
@{version=$tag;source=$release.html_url;sha256=$actual;base=$base;image='oncall-minio:20241218-official-binary';preparedAt=[DateTime]::UtcNow.ToString('o')} | ConvertTo-Json | Set-Content -LiteralPath (Join-Path $context 'release.json') -Encoding utf8
Write-Output '同版本 MinIO 官方二进制已校验并构建本地镜像。'
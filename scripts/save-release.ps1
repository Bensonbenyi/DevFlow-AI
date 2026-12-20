# 发布前独立归档已验证的应用与镜像，避免重建浮动标签后丢失上版执行器。
param(
    [Parameter(Mandatory)][ValidatePattern('^[a-z0-9][a-z0-9-]{0,40}$')][string]$Release,
    [string]$Jar='server/target/devflow-1.0.0.jar',
    [string]$Image='devflow-worker:i04'
)
$ErrorActionPreference='Stop'
Set-Location "$PSScriptRoot/.."
$folder=".local/releases/$Release"
$tag="devflow-worker:release-$Release"
if(Test-Path -LiteralPath $folder){throw 'Release directory already exists'}
$id=docker image inspect --format '{{.Id}}' -- $Image
if($LASTEXITCODE -or $id -notmatch '^sha256:[a-f0-9]{64}$'){throw 'Missing worker image'}
if(docker image ls -q --filter "reference=$tag"){throw 'Release tag already exists'}
New-Item -ItemType Directory -Path $folder | Out-Null
Copy-Item -LiteralPath $Jar -Destination "$folder/app.jar"
docker tag $id $tag
if($LASTEXITCODE){throw 'Tag failed'}
docker save -o "$folder/worker.tar" $tag
if($LASTEXITCODE){throw 'Image export failed'}
# 只保存版本标识和文件摘要，不打包环境变量与应用工作目录。
@{
    release=$Release
    worker=$id
    tag=$tag
    jarSha256=(Get-FileHash "$folder/app.jar").Hash
    imageSha256=(Get-FileHash "$folder/worker.tar").Hash
    api=1
    event=1
    protocol=1
} | ConvertTo-Json | Set-Content "$folder/manifest.json" -Encoding utf8
Write-Output $folder

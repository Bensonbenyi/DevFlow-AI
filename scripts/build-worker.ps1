# 构建独立文件工具镜像，只给 Docker 发送白名单类、Jackson 和已校验的 Git 源码。
. "$PSScriptRoot/env.ps1"
$image=$env:DEVFLOW_WORKER_IMAGE
if(!$image){
  $config=Get-Content server/src/main/resources/application.properties -Raw -Encoding utf8 | ConvertFrom-StringData
  $image=$config['devflow.worker.image']
}
if(!$image){throw 'Missing devflow.worker.image'}
$archive='.local/git.tar.xz'
if(!(Test-Path $archive)){
  Invoke-Checked curl.exe -fsSL --retry 3 https://mirrors.edge.kernel.org/pub/software/scm/git/git-2.56.1.tar.xz -o $archive
}
if((Get-FileHash $archive).Hash -ne 'f0b0bf89264b9bd2e1c640363e7529643989da76281600473c50745cd34a607f'){throw 'Unexpected Git checksum'}
$context='server/target/worker'
Invoke-Checked .\mvnw.cmd -B -ntp -f server/pom.xml compile dependency:copy-dependencies '-DincludeArtifactIds=jackson-core,jackson-databind,jackson-annotations' '-DoutputDirectory=target/worker/lib'
Copy-Item $archive $context
Copy-Item demo/Check.java $context
$classes="$context/classes/io/devflow"
New-Item -ItemType Directory -Force $classes | Out-Null
foreach($name in 'worker/OfflineCheck','worker/Worker','worker/Worker$Channel','git/GitProcess','worker/FileTools','worker/PatchCollector','domain/Command','domain/Failure','domain/Action'){
  $dest=Join-Path $classes "$name.class"
  New-Item -ItemType Directory -Force (Split-Path $dest) | Out-Null
  Copy-Item -LiteralPath "server/target/classes/io/devflow/$name.class" -Destination $dest
}
Invoke-Checked docker build --platform linux/amd64 -f server/Dockerfile -t $image $context
Invoke-Checked docker image inspect --format '{{.Id}}' $image

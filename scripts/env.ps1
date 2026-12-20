# 加载项目环境和隔离的本机数据库凭据。
$ErrorActionPreference='Stop'
Set-Location "$PSScriptRoot/.."
$jdk='C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot'
if(Test-Path -LiteralPath "$jdk\bin\java.exe"){ $env:JAVA_HOME=$jdk }
# 无有效 JDK 时保留原 PATH，避免从当前盘根目录的 bin 查找程序。
if($env:JAVA_HOME -and (Test-Path -LiteralPath "$env:JAVA_HOME\bin\java.exe")){
  $bin=Join-Path $env:JAVA_HOME 'bin'
  if(($env:Path -split ';')[0] -ne $bin){ $env:Path="$bin;$env:Path" }
}
if(!(Test-Path .local)){New-Item -ItemType Directory .local | Out-Null}
if(!(Test-Path .env)){Copy-Item .env.example .env}
if(!(Test-Path .local/db.env)){
  'DB_ADMIN','DB_PASSWORD','DB_MIG' | ForEach-Object { "$_=$([guid]::NewGuid().ToString('N'))" } | Set-Content .local/db.env -Encoding ascii
}
# 首次部署只生成一次随机管理员口令，文件已从版本控制中排除。
if(!(Test-Path .local/admin.env)){
  "DEVFLOW_ADMIN_PASSWORD=$([guid]::NewGuid().ToString('N'))" | Set-Content .local/admin.env -Encoding ascii
}
Get-Content .env,.local/db.env,.local/admin.env -Encoding utf8 | ForEach-Object {
  if($_ -match '^(DEVFLOW_ADMIN_PASSWORD|ZHIPU_API_KEY|DEVFLOW_REMOTE|DEVFLOW_INSTANCE|DEVFLOW_WORKER_IMAGE|DEVFLOW_LOCAL|DEVFLOW_LOCAL_DIRECTORY|DEVFLOW_BRANCH|DEVFLOW_ASKPASS|DEVFLOW_SSH_KEY|DEVFLOW_KNOWN_HOSTS|DB_PASSWORD|DB_ADMIN|DB_MIG)=(.+)$'){[Environment]::SetEnvironmentVariable($Matches[1],$Matches[2].Trim())}
}
# 当外部命令返回非零退出码时立即停止脚本。
function Invoke-Checked { param($exe) & $exe @args; if($LASTEXITCODE){throw "Command failed $exe"} }

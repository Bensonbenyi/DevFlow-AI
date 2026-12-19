# 初始化数据库、执行独立迁移并准备本机演示仓库。
. "$PSScriptRoot/env.ps1"
Invoke-Checked docker compose --env-file .local/db.env up -d --wait
$env:FLYWAY_USER='flow_migrate'
$env:FLYWAY_PASSWORD=$env:DB_MIG
try {
  foreach($db in 'devflow','devflow_test'){
    $env:FLYWAY_URL="jdbc:postgresql://127.0.0.1:55437/$db"
    Invoke-Checked .\mvnw.cmd -f server/pom.xml flyway:migrate
  }
} finally {Remove-Item Env:FLYWAY_PASSWORD,Env:FLYWAY_USER,Env:FLYWAY_URL -ErrorAction SilentlyContinue}
. "$PSScriptRoot/demo.ps1"

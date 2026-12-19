# 在前台运行同源应用，适用于本机调试。
. "$PSScriptRoot/env.ps1"
Invoke-Checked docker compose --env-file .local/db.env up -d --wait
$jar='server/target/devflow-1.0.0.jar'
if(!(Test-Path $jar)){throw 'Run scripts/setup.ps1 and scripts/verify.ps1 first.'}
Remove-Item Env:DB_ADMIN,Env:DB_MIG -ErrorAction SilentlyContinue
Invoke-Checked java '-XX:ActiveProcessorCount=2' '-Xms128m' '-Xmx512m' -jar $jar

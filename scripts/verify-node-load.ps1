# 在临时库执行三分钟远端压测，复用已构建的 JAR、Worker 与 Chrome 环境。
. "$PSScriptRoot/env.ps1"
$db='node_'+[guid]::NewGuid().ToString('N').Substring(0,12)
Invoke-Checked docker compose --env-file .local/db.env exec -T db createdb -U postgres -O flow_migrate $db
try{
    $env:FLYWAY_USER='flow_migrate'
    $env:FLYWAY_PASSWORD=$env:DB_MIG
    Invoke-Checked .\mvnw.cmd -B -ntp -f server/pom.xml flyway:migrate "-Dflyway.url=jdbc:postgresql://127.0.0.1:55437/$db" dependency:build-classpath "-Dmdep.outputFile=target/load-classpath.txt"
    Remove-Item Env:FLYWAY_PASSWORD,Env:FLYWAY_USER,Env:DB_ADMIN,Env:DB_MIG,Env:ZHIPU_API_KEY -ErrorAction SilentlyContinue
    $libs=Get-Content server/target/load-classpath.txt -Raw
    Invoke-Checked java '-XX:ActiveProcessorCount=2' '-Xmx512m' -cp "server/target/classes;$libs" scripts/diagnostics/RemoteLoad.java $db
}finally{
    Invoke-Checked docker compose --env-file .local/db.env exec -T db dropdb -U postgres $db
}

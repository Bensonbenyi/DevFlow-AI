# 使用独立临时库和专属实例模拟掉电现场，验证恢复、停止原因和排队续跑。
. "$PSScriptRoot/env.ps1"
$tag='restart-'+[guid]::NewGuid().ToString('N').Substring(0,12)
$name=$tag.Replace('-','_')
$folder=".local/$tag"
$jar='server/target/devflow-1.0.0.jar'
if(!(Test-Path $jar)){throw 'Build the application first'}
New-Item -ItemType Directory -Path "$folder/work/1-1" | Out-Null
# 所有数据库操作仅对本轮新建库生效。
function Invoke-RecoverySql([string]$sql) {
  Invoke-Checked docker compose --env-file .local/db.env exec -T db psql -U flow_migrate -d $name -At -v ON_ERROR_STOP=1 -c $sql
}
Invoke-Checked docker compose --env-file .local/db.env exec -T db createdb -U postgres -O flow_migrate $name
try {
  $env:FLYWAY_USER='flow_migrate'
  $env:FLYWAY_PASSWORD=$env:DB_MIG
  try{
    Invoke-Checked ./mvnw.cmd -B -ntp -f server/pom.xml flyway:migrate "-Dflyway.url=jdbc:postgresql://127.0.0.1:55437/$name"
  } finally { Remove-Item Env:FLYWAY_USER,Env:FLYWAY_PASSWORD -ErrorAction SilentlyContinue }
  Invoke-RecoverySql @"
insert into tasks(request_id,title,repo_id,source,branch,sha,file,description,acceptance_criteria,status,attempt,started_at)
select n::text,'restart','greeting-demo','LOCAL','main',repeat('a',40),'Greeting.java','x','y',
case n when 1 then 'RUNNING' when 2 then 'QUEUED' else 'PENDING_REVIEW' end,
case n when 2 then 0 else 1 end,case n when 2 then null else now() end from generate_series(1,3) n;
update execution_slots set task_id=1,attempt=1;
insert into task_artifacts(task_id,patch,bytes,digest) values(3,'sample',6,encode(sha256('sample'::bytea),'hex'));
"@
  $image=if($env:DEVFLOW_WORKER_IMAGE){$env:DEVFLOW_WORKER_IMAGE}else{'devflow-worker:i04'}
  $cid=Invoke-Checked docker run -di --network none --name "devflow-$tag-1-1" --label "devflow.instance=$tag" --label devflow.task=1 --label devflow.attempt=1 --entrypoint sleep $image 120
  foreach($round in 1,2){
    if($round -eq 2){
      Invoke-RecoverySql @"
insert into tasks(request_id,title,repo_id,source,branch,sha,file,description,acceptance_criteria,status,attempt,started_at,reason)
values('stop','restart','greeting-demo','LOCAL','main',repeat('a',40),'Greeting.java','x','y','STOPPING',1,now(),'CANCELED');
update execution_slots set task_id=4,attempt=1;
"@
    }
    $params=@('-XX:ActiveProcessorCount=2','-Xmx256m','-jar',$jar,'--server.port=0',"--devflow.instance=$tag","--devflow.home=$folder","--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/$name",'--ZHIPU_API_KEY=')
    $app=Start-Process java -ArgumentList $params -WindowStyle Hidden -PassThru -RedirectStandardOutput "$folder/app$round.log" -RedirectStandardError "$folder/app$round.err"
    try{
      foreach($i in 1..40){
        Start-Sleep -Seconds 1
        if($app.HasExited){throw 'Recovery instance exited'}
        $states=Invoke-RecoverySql "select string_agg(status||':'||coalesce(reason,'')||':'||attempt,',' order by id) from tasks"
        $expected='FAILED:INTERRUPTED:1,FAILED:PREPARE_FAILED:1,PENDING_REVIEW::1'
        if($round -eq 2){$expected+=',CANCELED:CANCELED:1'}
        if($states -eq $expected){break}
      }
      if($states -ne $expected){throw "Unexpected states $states"}
      if((Invoke-RecoverySql "select count(*) from execution_slots where task_id is not null") -ne '0'){throw 'Slot occupied'}
      if((Invoke-RecoverySql "select patch from task_artifacts where task_id=3") -ne 'sample'){throw 'Artifact changed'}
      if((Test-Path "$folder/work/1-1") -or (Invoke-Checked docker ps -aq --filter "label=devflow.instance=$tag")){throw 'Cleanup incomplete'}
      Write-Output "Recovery $round $states"
    }finally{
      if(!$app.HasExited){Stop-Process -InputObject $app; $app.WaitForExit()}
    }
  }
} finally {
  if($cid -and ($cid -match '^[0-9a-f]{64}$') -and (docker ps -aq --filter "id=$cid" --filter "label=devflow.instance=$tag")){
    Invoke-Checked docker rm -f $cid
  }
  Invoke-Checked docker compose --env-file .local/db.env exec -T db dropdb -U postgres $name
}

# 在临时库验证空库安装、V2 数据升级和隔离清理，默认单独运行迁移测试。
param([switch]$Full)
. "$PSScriptRoot/env.ps1"
$suffix='_'+[guid]::NewGuid().ToString('N')
$empty="i02_empty$suffix"
$copy="i02_copy$suffix"
$retention="retention$suffix"
$created=@()

# 使用本项目的 PostgreSQL 容器执行管理命令，任一步失败立即终止。
function Invoke-FixtureDb {
  Invoke-Checked docker compose --env-file .local/db.env exec -T db @args
}

# 只让 Flyway 子进程接收迁移凭据，V2 用于构造升级前的历史数据。
function Update-FixtureDb($name,$target){
  $env:FLYWAY_USER='flow_migrate'
  $env:FLYWAY_PASSWORD=$env:DB_MIG
  try {
    Invoke-Checked .\mvnw.cmd -B -ntp -f server/pom.xml flyway:migrate "-Dflyway.url=jdbc:postgresql://127.0.0.1:55437/$name" "-Dflyway.target=$target"
  } finally {
    Remove-Item Env:FLYWAY_PASSWORD,Env:FLYWAY_USER -ErrorAction SilentlyContinue
  }
}

# 对旧任务列、事件和补丁做相等性比对，忽略新版新增的任务和产物字段。
function Get-FixtureSnapshot {
  $sql=@"
select (to_jsonb(t)-'title'-'queued_at'-'started_at'-'finished_at'-'scope'-'log_bytes'-'log_truncated'-'source_task_id'-'expired_at'-'expired_digest'-'ref_checked'-'review_agent')::text,
       (select jsonb_agg(e order by seq) from task_events e where task_id=t.id),
       (select to_jsonb(a)-'file_stats'-'agent_review' from task_artifacts a where task_id=t.id)
from tasks t order by t.id
"@
  Invoke-FixtureDb psql -U flow_migrate -d $copy -At -v ON_ERROR_STOP=1 -c $sql
}

try {
  foreach($name in $empty,$copy,$retention){
    Invoke-FixtureDb createdb -U postgres -O flow_migrate $name
    $created+=$name
  }
  Update-FixtureDb $retention latest
  Update-FixtureDb $empty latest
  Update-FixtureDb $copy 2
  $seed=@"
insert into tasks(request_id,repo_id,source,branch,sha,file,description,acceptance_criteria,
                  status,phase,seq,version,reviewer,comment,reviewed_at)
values('legacy','cloud','REMOTE','main',repeat('a',40),'Greeting.java',repeat('abc',30),'checks',
       'ACCEPTED','DONE',3,3,'local','verified',now());
insert into task_events(task_id,seq,attempt,type,message) values
  (1,1,1,'status','RUNNING'),(1,2,1,'status','PENDING_REVIEW'),(1,3,1,'status','ACCEPTED');
insert into task_artifacts(task_id,patch,bytes,digest)
values(1,'sample',6,encode(sha256('sample'::bytea),'hex'));
"@
  Invoke-FixtureDb psql -U flow_migrate -d $copy -v ON_ERROR_STOP=1 -c $seed
  $before=Get-FixtureSnapshot
  Update-FixtureDb $copy latest
  $goals=@('verify','-Dit.test=MigrationIT,RetentionIT')
  if($Full){$goals=@('clean','verify','dependency:tree','-DoutputType=json','-DoutputFile=target/tree.json')}
  Invoke-Checked .\mvnw.cmd -B -ntp -f server/pom.xml '-DmigrationCheck=true' "-DmigrationSuffix=$suffix" @goals
  if(!$before -or $before -cne (Get-FixtureSnapshot)){throw 'Legacy task, events or patch changed'}
} finally {
  # 仅清理本次确认创建成功的临时库，不触碰手工验收库。
  foreach($name in $created){Invoke-FixtureDb dropdb -U postgres $name}
}

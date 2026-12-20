/** 通过 R2DBC 保存任务、事件、名额和补丁。 */
package io.devflow.task;
import io.devflow.domain.Actor;
import io.devflow.agent.ReviewReport;
import io.devflow.domain.Command;
import io.devflow.domain.Created;
import io.devflow.domain.Event;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.domain.ModelCall;
import io.devflow.worker.Worker;

import io.r2dbc.spi.Readable;
import java.time.*;
import java.util.*;
import java.security.MessageDigest;
import java.nio.charset.StandardCharsets;
import org.springframework.r2dbc.core.DatabaseClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.reactive.TransactionalOperator;
import reactor.core.publisher.*;

@Component
public class Store {
    public final DatabaseClient db;
    public final TransactionalOperator tx;
    /** 绑定数据库客户端和事务边界。 */
    public Store(DatabaseClient db,TransactionalOperator tx){this.db=db;this.tx=tx;}

    /** 审计仅保存可检索的主体、动作和对象，不记录任务正文或密码。 */
    public Mono<Void> audit(String actor,String action,Long task,String source,String target,String reason){
        return db.sql("""
            insert into audit_logs(actor,action,task_id,source_id,target_user,result,reason)
            values(:actor,:action,:task,:source,:target,:result,:reason)
            """).bind("actor",redact(actor)).bind("action",action).bind("task",parameter(Long.class,task))
            .bind("source",parameter(Long.class,source==null?null:Long.valueOf(source)))
            .bind("target",parameter(String.class,redact(target))).bind("result",action.equals("DENIED")?"DENIED":"OK")
            .bind("reason",parameter(String.class,reason)).then();
    }
    /** 按响应式上下文记录操作，调度器与无会话的内部操作归为 SYSTEM。 */
    public Mono<Void> audit(String action,Long task,String source,String target){
        return org.springframework.security.core.context.ReactiveSecurityContextHolder.getContext()
            .map(c->((Actor)c.getAuthentication().getPrincipal()).username()).defaultIfEmpty("SYSTEM")
            .flatMap(actor->audit(actor,action,task,source,target,null));
    }
    /** 将同一行的请求与运行信息还原为任务快照。 */
    public static Job map(Readable r){
        var c=new Command(r.get("request_id",String.class),r.get("repo_id",String.class),r.get("branch",String.class),
            r.get("file",String.class),r.get("description",String.class),r.get("acceptance_criteria",String.class),r.get("agent",String.class),r.get("title",String.class),r.get("scope",String.class),Objects.toString(r.get("source_task_id",Long.class),null),r.get("review_agent",String.class));
        return new Job(r.get("id",Long.class),r.get("attempt",Integer.class),c,r.get("source",String.class),
            r.get("sha",String.class),r.get("status",String.class),r.get("phase",String.class),r.get("version",Long.class),
            r.get("seq",Long.class),r.get("created_at",OffsetDateTime.class).toInstant(),
            time(r,"started_at"),r.get("reason",String.class),
            r.get("reviewer",String.class),r.get("comment",String.class),r.get("creator_id",String.class),time(r,"reviewed_at"),time(r,"expired_at"));
    }
    /** 调度和授权共用按编号查询，HTTP 入口另行检查归属。 */
    public Mono<Job> get(long id){
        return db.sql("select * from tasks where id=:id").bind("id",id)
            .map(Store::map).one().switchIfEmpty(Mono.error(new Failure(404,"NOT_FOUND")));
    }
    /** 只读取当前占用名额的任务。 */
    public Mono<Job> active(){
        return db.sql("select * from tasks where id=(select task_id from execution_slots where id=1)").map(Store::map).one();
    }
    /** 相同请求号仅允许重放规范化后相同的输入。 */
    public Mono<Created> replay(Command c){return replay(c,"local");}
    /** 请求号只在同一创建人内唯一。 */
    public Mono<Created> replay(Command c,String actor){
        return db.sql("select * from tasks where creator_id=:actor and request_id=:req").bind("actor",actor).bind("req",c.requestId())
            .map(Store::map).one().map(j->{
                if(!j.input().equals(c)) throw new Failure(409,"REQUEST_CONFLICT");
                return new Created(j,false);
            });
    }
    /** 串行提交入队记录并复查请求号，避免较早的入队时间晚于后续任务提交。 */
    public Mono<Created> create(Command c,String source,String sha){return create(c,source,sha,"local");}
    /** 归属只来自已认证主体。 */
    public Mono<Created> create(Command c,String source,String sha,String actor){
        var insert=db.sql("""
            insert into tasks(source_task_id,creator_id,request_id,repo_id,branch,file,description,acceptance_criteria,source,sha,title,scope,agent,model,review_agent)
            values(:parent,:actor,:req,:repo,:branch,nullif(:file,''),:description,:criteria,:source,:sha,:title,:scope,:agent,:model,:reader) returning *
            """).bind("parent",parameter(Long.class,c.sourceTaskId()==null?null:Long.valueOf(c.sourceTaskId())))
            .bind("actor",actor).bind("req",c.requestId()).bind("repo",c.repoId()).bind("branch",c.branch()).bind("scope",c.scope()).bind("file",c.directory()?"":c.file())
            .bind("description",c.description()).bind("criteria",c.acceptanceCriteria()).bind("source",source).bind("sha",sha)
            .bind("reader",parameter(String.class,c.reviewAgent()))
            .bind("agent",Objects.toString(c.agent(),"builtin")).bind("model","codex".equals(c.agent())?"gpt-5.4-mini":"glm-5.3-flash")
            .bind("title",c.title()).map(Store::map).one()
            .flatMap(j->db.sql("insert into dispatch_outbox(task_id,attempt) values(:id,:a)")
                .bind("id",j.id()).bind("a",j.attempt()+1).then().then(event(j,"status","QUEUED")).then(audit(c.sourceTaskId()==null?"CREATE":"REDO",j.id(),c.sourceTaskId(),null)).then(get(j.id())).map(job->new Created(job,true)));
        Mono<Created> result=lockSlot().flatMap(free->replay(c,actor).switchIfEmpty(insert));
        // Mono 重载通过 singleOrEmpty 等待事务完成，提交失败时不会向 API 发出创建结果。
        return tx.transactional(result);
    }
    /** 提交和领取必须锁同一行。 */
    public Mono<Boolean> lockSlot(){return new QueueStore(this).lockSlot();}
    /** 领取后再把任务交给调度器。 */
    public Mono<Job> claim(){return new QueueStore(this).claim(0,0);}
    /** 只有通知中的任务及代次仍是队首时才领取。 */
    public Mono<Job> claim(long id,int attempt){return new QueueStore(this).claim(id,attempt);}
    public record Summary(String id,String title,String creator,String agent,boolean accessible,String status,Long position,Instant queuedAt,Instant startedAt,Instant finishedAt){}
    public record Page(int capacity,int running,long queued,long total,List<Summary> items){}
    /** 转换允许为空的数据库时间戳。 */
    public static Instant time(Readable row,String name){
        OffsetDateTime value=row.get(name,OffsetDateTime.class);
        return value==null?null:value.toInstant();
    }
    /** 内部回归查询全局历史，排位不受分页影响。 */
    public Mono<Page> list(int page,int size){return list(page,size,new Actor("local","local",true,0),"all","","");}
    /** 先计算全队排位，再按当前账号筛选；团队列表不返回标题或代码。 */
    public Mono<Page> list(int page,int size,Actor actor,String view,String status,String agent){
        Failure.require(Set.of("all","mine","team","review").contains(view),"INVALID_VIEW");
        Failure.require(page>=1 && size>=1 && size<=100,"INVALID_PAGE");
        return db.sql("""
            with queue as (
              select id,row_number() over(order by queued_at,id) as position
              from tasks where status='QUEUED'
            ), visible as (
              select t.id,case when :view='team' then null else title end as title,
                coalesce(u.username,t.creator_id) as creator,t.agent,t.status,t.queued_at,t.started_at,t.finished_at,
                (:admin or t.creator_id=:actor) as accessible
              from tasks t left join users u on u.id=t.creator_id
              where (:admin or exists(select 1 from repository_grants g where g.user_id=:actor and g.repo_id=t.repo_id))
                and (case when :view='team' then t.status in ('QUEUED','RUNNING','STOPPING') and (t.creator_id<>'local' or :admin)
                          when :view='mine' then t.creator_id=:actor
                          else :admin or t.creator_id=:actor end)
                and (:view<>'review' or t.status='PENDING_REVIEW')
                and (:status='' or t.status=:status) and (:agent='' or t.agent=:agent)
            ), stats as (
              select (task_id is not null)::int as running,(select count(*) from queue) as queued,
                     (select count(*) from visible) as total from execution_slots where id=1
            ), history as (
              select * from visible order by case when :view='team' then queued_at end,case when :view='team' then id end,id desc limit :size offset :skip
            )
            select * from stats left join history on true left join queue using(id) order by case when :view='team' then queued_at end,case when :view='team' then id end,id desc
            """).bind("actor",actor.id()).bind("admin",actor.admin()).bind("view",view)
            .bind("status",status).bind("agent",agent).bind("size",size).bind("skip",(long)(page-1)*size).map(r->{
                Long id=r.get("id",Long.class);
                var items=id==null?List.<Summary>of():List.of(new Summary(id.toString(),r.get("title",String.class),
                    r.get("creator",String.class),r.get("agent",String.class),r.get("accessible",Boolean.class),r.get("status",String.class),r.get("position",Long.class),time(r,"queued_at"),time(r,"started_at"),time(r,"finished_at")));
                return new Page(1,r.get("running",Integer.class),r.get("queued",Long.class),r.get("total",Long.class),items);
            }).all().collectList().map(rows->{
                Page head=rows.getFirst();
                return new Page(head.capacity(),head.running(),head.queued(),head.total(),rows.stream().flatMap(p->p.items().stream()).toList());
            });
    }
    /** 在代次与状态匹配时分配序号并写入事件。 */
    public Mono<Void> event(Job j,String type,String message){
        return event(j,type,message,null);
    }
    private static final int LOG_LIMIT=2*1024*1024;
    private List<String> credentials=List.of();

    /** 凭据只留在控制面，先处理较长的值以避免重叠部分暴露。 */
    @org.springframework.beans.factory.annotation.Autowired
    public void configure(org.springframework.core.env.Environment env){
        credentials=List.of("DEVFLOW_ADMIN_PASSWORD","ZHIPU_API_KEY","DEVFLOW_CODEX_KEY","DB_PASSWORD","DB_MIG","DB_ADMIN","DEVFLOW_TLS_PASSWORD","devflow.nodes.token","devflow.nodes.password","devflow.rabbit.password","spring.data.redis.password","server.ssl.key-store-password").stream()
            .map(env::getProperty).filter(v->v!=null&&!v.isBlank()).map(String::strip)
            .sorted(Comparator.comparingInt(String::length).reversed()).toList();
    }

    /** 在绑定 SQL 参数之前清理已配置凭据、常见密钥和 PostgreSQL 不接受的空字符。 */
    public String redact(String text){
        if(text==null)return null;
        for(String value:credentials)text=text.replace(value,"[已脱敏]");
        return Command.SECRET.matcher(text.replace('\0','�')).replaceAll("[已脱敏]");
    }

    /** 在任务锁内完成预算检查、分片、截断提示和计数，失败时一起回滚。 */
    public Mono<Void> event(Job j,String type,String message,ModelCall call){
        if(!"log".equals(type))return insertEvent(j,type,message,null);
        return db.sql("""
            select log_bytes,log_truncated from tasks
            where id=:id and attempt=:a and status=:status for update
            """).bind("id",j.id()).bind("a",j.attempt()).bind("status",j.status())
            .map(row->row.get("log_truncated",Boolean.class)?-1:row.get("log_bytes",Integer.class)).one()
            .switchIfEmpty(Mono.error(new Failure(409,"STATE_CONFLICT")))
            .flatMap(used->used<0?Mono.<Void>empty():appendLog(j,used,message,call)).as(tx::transactional);
    }

    /** 按完整码点保留前缀，每条最多 16 KiB，避免单条大日志撑满整个 SSE 解码缓冲。 */
    private Mono<Void> appendLog(Job j,int used,String message,ModelCall call){
        byte[] bytes=redact(message).getBytes(StandardCharsets.UTF_8);
        int limit=Math.min(bytes.length,LOG_LIMIT-used);
        var parts=new ArrayList<String>();
        int offset=0;
        while(offset<limit){
            int end=Math.min(limit,offset+16384);
            while(end>offset && end<bytes.length && (bytes[end]&0xc0)==0x80)end--;
            if(end==offset)break;
            parts.add(new String(bytes,offset,end-offset,StandardCharsets.UTF_8));
            offset=end;
        }
        boolean truncated=offset<bytes.length;
        ModelCall safe=call==null?null:new ModelCall(call.step(),redact(call.outcome()),redact(call.reportedModel()),
            call.totalTokens(),redact(call.tool()),call.elapsedMs());
        return Flux.range(0,parts.size()).concatMap(i->insertEvent(j,"log",parts.get(i),i==0?safe:null))
            .then(truncated?insertEvent(j,"log","后续日志已截断",null):Mono.empty())
            .then(db.sql("update tasks set log_bytes=:size,log_truncated=:cut where id=:id")
                .bind("size",used+offset).bind("cut",truncated).bind("id",j.id()).then());
    }

    /** 步骤、结果与日志共用一行，保证事件回放和统计一致。 */
    private Mono<Void> insertEvent(Job j,String type,String message,ModelCall call){
        return db.sql("""
            with changed as (
              update tasks set seq=seq+1,version=version+1,updated_at=now(),
                phase=case when :kind='phase' then :msg else phase end
              where id=:id and attempt=:a and status=:status returning id,seq,attempt)
            insert into task_events(task_id,seq,attempt,type,message,call_step,call_outcome,reported_model,total_tokens,tool_name,elapsed_ms)
            select id,seq,attempt,:kind,:msg,:step,:outcome,:model,:tokens,:tool,:elapsed from changed
            """).bind("kind",type).bind("msg",message).bind("id",j.id()).bind("a",j.attempt()).bind("status",j.status())
            .bind("step",parameter(Integer.class,call==null?null:call.step()))
            .bind("outcome",parameter(String.class,call==null?null:call.outcome()))
            .bind("model",parameter(String.class,call==null?null:call.reportedModel()))
            .bind("tokens",parameter(Integer.class,call==null?null:call.totalTokens()))
            .bind("tool",parameter(String.class,call==null?null:call.tool()))
            .bind("elapsed",parameter(Long.class,call==null?null:call.elapsedMs()))
            .fetch().rowsUpdated().map(Store::one).then();
    }
    /** R2DBC 绑定空值时需要提供数据库驱动能识别的类型。 */
    public static <T> Object parameter(Class<T> type,T value){
        return value==null?io.r2dbc.spi.Parameters.in(type):value;
    }
    /** 读取逐轮数据，兼容 V1 以及不涉及模型的状态和阶段事件。 */
    public static ModelCall call(Readable row){
        Integer step=row.get("call_step",Integer.class);
        return step==null?null:new ModelCall(step,row.get("call_outcome",String.class),
            row.get("reported_model",String.class),row.get("total_tokens",Integer.class),
            row.get("tool_name",String.class),row.get("elapsed_ms",Long.class));
    }
    /** 条件写入必须恰好影响一行。 */
    public static long one(long n){if(n!=1) throw new Failure(409,"STATE_CONFLICT"); return n;}
    /** 按提交序号返回游标之后的下一批事件。 */
    public Flux<Event> events(long id,long cursor){
        return db.sql("select * from task_events where task_id=:id and seq>:cursor order by seq limit 64")
            .bind("id",id).bind("cursor",cursor).map(r->new Event(""+id,r.get("seq",Long.class),
                r.get("attempt",Integer.class),r.get("v",Integer.class),r.get("type",String.class),
                r.get("message",String.class),r.get("at",OffsetDateTime.class).toInstant(),call(r))).all();
    }
    /** 预览读取已落库的文件统计，旧任务按补丁即时计算。 */
    public Mono<Map<String,Object>> preview(long id){
        return db.sql("""
            select patch,file_stats::text as stats,agent_review::text as report,(
                select message from task_events e
                where e.task_id=tasks.id and e.attempt=tasks.attempt and e.type='phase'
                  and e.message like 'VERIFY %' and right(e.message,64)=task_artifacts.digest
                order by seq desc limit 1
            ) as evidence from task_artifacts join tasks on id=task_id where id=:id
            """)
            .bind("id",id).map(r->{
                String patch=r.get("patch",String.class),stats=r.get("stats",String.class);
                Map<String,Object> preview=new LinkedHashMap<>();
                preview.put("patch",patch);
                preview.put("verification",Objects.toString(r.get("evidence"),"NOT_RUN"));
                preview.put("files",stats==null?PatchStats.parse(patch):Worker.JSON.readTree(stats));
                if(r.get("report",String.class)!=null)preview.put("agentReview",Worker.JSON.readTree(r.get("report",String.class)));
                return preview;
            }).one().switchIfEmpty(Mono.error(new Failure(404,"NO_PATCH")));
    }

    /** 保存 UTF-8 补丁、字节数与 SHA-256 摘要。 */
    public Mono<Void> artifact(long id,String patch){return artifact(id,patch,null);}
    /** 审查结果和补丁不可分离，摘要由数据库再次核对。 */
    private Mono<Void> artifact(long id,String patch,ReviewReport report){
        return Mono.defer(()->{
            try {
                byte[] data=patch.getBytes(StandardCharsets.UTF_8);
                String digest=HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(data));
                return db.sql("insert into task_artifacts(task_id,patch,bytes,digest,file_stats,agent_review) values(:id,:patch,:size,:digest,cast(:stats as jsonb),cast(:report as jsonb))")
                    .bind("report",parameter(String.class,report==null?null:Worker.JSON.writeValueAsString(report)))
                    .bind("id",id).bind("patch",patch).bind("size",data.length).bind("digest",digest)
                    .bind("stats",Worker.JSON.writeValueAsString(PatchStats.parse(patch))).then();
            }catch(Exception e){return Mono.error(e);}
        });
    }
    /** 通过行锁串行化领取和取消，重复取消返回首次结果。 */
    public Mono<Job> cancel(long id){
        return db.sql("select * from tasks where id=:id for update").bind("id",id).map(Store::map).one()
            .switchIfEmpty(Mono.error(new Failure(404,"NOT_FOUND"))).flatMap(j->{
                if(Set.of("STOPPING","CANCELED").contains(j.status()))return Mono.just(j);
                boolean queued=j.status().equals("QUEUED");
                if(!queued&&!j.status().equals("RUNNING"))return Mono.error(new Failure(409,"STATE_CONFLICT"));
                return db.sql("""
                    update tasks set status=:s,reason='CANCELED',
                    phase=case when :q then 'DONE' else phase end,
                    finished_at=case when :q then clock_timestamp() else finished_at end
                    where id=:id and status=:old and attempt=:a and version=:v returning *
                    """).bind("s",queued?"CANCELED":"STOPPING").bind("q",queued).bind("id",id)
                    .bind("old",j.status()).bind("a",j.attempt()).bind("v",j.version()).map(Store::map).one()
                    .switchIfEmpty(Mono.error(new Failure(409,"STATE_CONFLICT")))
                    .flatMap(next->event(next,"status",next.status()).then(audit("CANCEL",id,null,null)).then(get(id)));
            }).as(tx::transactional);
    }
    /** 超时先保存停止原因，重启时按该原因清理并释放名额。 */
    public Mono<Job> stopping(Job j){
        return db.sql("""
            update tasks set status='STOPPING',reason='TIMEOUT'
            where id=:id and attempt=:a and status='RUNNING' returning *
            """).bind("id",j.id()).bind("a",j.attempt()).map(Store::map).one()
            .switchIfEmpty(Mono.error(new Failure(409,"STATE_CONFLICT")))
            .flatMap(stopped->event(stopped,"status","STOPPING / TIMEOUT").thenReturn(stopped))
            .as(tx::transactional);
    }
    /** 远端只允许在有效租约内完成并收到停止确认的候选结果。 */
    private Mono<Void> publish(Job j,String patch,ReviewReport report){
        return db.sql("""
            select not exists(select from execution_leases where task_id=:id and attempt=:a
                and (stopped_at is null or stopped_at>=expires_at))
            """).bind("id",j.id()).bind("a",j.attempt()).map(r->r.get(0,Boolean.class)).one()
            .flatMap(valid->valid?commitResult(j,patch,null,report):commitResult(j,null,"INTERRUPTED"));
    }
    /** 控制面复核工作容器返回的补丁，真实凭据始终留在控制面。 */
    public Mono<Void> settle(Job j,String patch,String reason){return settle(j,patch,reason,null);}
    /** 选定独立审查时必须附带同一补丁的真实报告或明确失败记录。 */
    public Mono<Void> settle(Job j,String patch,String reason,ReviewReport report){
        if(reason==null&&j.input().reviewAgent()!=null&&report==null)return commitResult(j,null,"REVIEW_FAILED");
        if(reason==null && (patch.getBytes(StandardCharsets.UTF_8).length>1048576 ||
                patch.indexOf(0)>=0 || !patch.equals(redact(patch)) ||
                patch.lines().anyMatch(line->line.equals("GIT binary patch")||line.startsWith("Binary files "))))
            return commitResult(j,null,"DIFF_BLOCKED");
        return reason==null?publish(j,patch,report):commitResult(j,patch,reason);
    }

    /** 校验代次与版本，同时提交结果、事件、产物和名额释放。 */
    private Mono<Void> commitResult(Job j,String patch,String reason){return commitResult(j,patch,reason,null);}
    /** 将只读意见附在唯一产物上，不能改变人工结论。 */
    private Mono<Void> commitResult(Job j,String patch,String reason,ReviewReport report){
        String status=reason==null?"PENDING_REVIEW":"CANCELED".equals(reason)?"CANCELED":"FAILED";
        return get(j.id()).flatMap(current->db.sql("""
            update tasks set status=:s,reason=nullif(:r,''),phase='DONE',finished_at=clock_timestamp() where id=:id and attempt=:a
            and status=:expected and version=:version and not exists(select from execution_leases
              where task_id=:id and attempt=:a and stopped_at is null) returning *
            """).bind("id",j.id()).bind("a",j.attempt()).bind("s",status).bind("r",reason==null?"":reason)
            .bind("expected",j.status()).bind("version",current.version()).map(Store::map).one()).switchIfEmpty(Mono.error(new Failure(409,"STATE_CONFLICT")))
            .flatMap(done->(reason==null?(report==null?artifact(j.id(),patch):artifact(j.id(),patch,report)):Mono.<Void>empty())
                .then(event(done,"status",reason==null||status.equals(reason)?status:status+" / "+reason))
                .then(("INTERRUPTED".equals(reason)||"TIMEOUT".equals(reason))?
                    audit("SYSTEM",reason,j.id(),null,null,reason):Mono.empty())
                .then(db.sql("update execution_slots set task_id=null,attempt=null where task_id=:id and attempt=:a")
                    .bind("id",j.id()).bind("a",j.attempt()).fetch().rowsUpdated().map(Store::one))).then().as(tx::transactional);
    }
    /** 读取已经发布的补丁，HTTP 接口须先验证归属。 */
    public Mono<String> diff(long id){
        return db.sql("select patch from task_artifacts join tasks on id=task_id where id=:id")
            .bind("id",id).map(r->r.get("patch",String.class)).one().switchIfEmpty(Mono.error(new Failure(404,"NO_PATCH")));
    }
    /** 校验意见并通过条件更新防止重复或并发验收。 */
    public Mono<Job> review(long id,String decision,String comment){return review(id,decision,comment,"local");}
    /** 记录真实验收人。 */
    public Mono<Job> review(long id,String decision,String comment,String reviewer){
        String note=comment==null?"":comment.strip();
        Failure.require(("ACCEPT".equals(decision)||("REJECT".equals(decision)&&!note.isBlank()))&&note.length()<=1000,"INVALID_REVIEW");
        Command.safe(note);
        String status=decision.equals("ACCEPT")?"ACCEPTED":"REJECTED";
        return get(id).flatMap(j->db.sql("""
            update tasks set status=:s,reviewer=:reviewer,comment=:note,reviewed_at=now()
            where id=:id and status='PENDING_REVIEW' and version=:v returning *
            """).bind("reviewer",reviewer).bind("s",status).bind("id",id).bind("note",note).bind("v",j.version()).map(Store::map).one()
            .switchIfEmpty(Mono.error(new Failure(409,"STATE_CONFLICT")))
            .flatMap(done->event(done,"status",status).then(audit(decision,id,null,null)).then(get(id)))).as(tx::transactional);
    }
}

/** 提供 v1 任务、事件流和补丁验收接口。 */
package io.devflow;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.*;

@RestController
@RequestMapping("/api/v1")
class Api {
    final java.util.concurrent.atomic.AtomicInteger subscribers=new java.util.concurrent.atomic.AtomicInteger();
    final Store store;
    final Repositories repos;
    final Runner runner;
    final ModelClient model;
    /** 注入持久化、仓库、调度及模型服务。 */
    Api(Store store,Repositories repos,Runner runner,ModelClient model){
        this.store=store;this.repos=repos;this.runner=runner;this.model=model;
    }
    /** 仅暴露允许用户选择和查看的配置。 */
    @GetMapping("/options")
    Mono<Map<String,Object>> options(){
        return AccessPolicy.current().flatMap(a->Flux.fromIterable(repos.sources.keySet())
            .filterWhen(repo->AccessPolicy.permitted(store,a,repo.repoId())).collectList()
            .map(visible->Map.<String,Object>of("v",1,"user",a.username(),"admin",a.admin(),"repositories",visible,
            "agent","builtin","model",GlmClient.MODEL,"thinking",true,"configured",model.ready())));
    }

    record View(String id,String creator,String source,String sha,Command input,String status,String phase,
                long version,long seq,Instant createdAt,String reason,String reviewer,Instant reviewedAt,String comment,Instant expiredAt,List<String> actions){
        /** 把长整型任务号转换为字符串并计算允许的操作。 */
        View(Job j){this(""+j.id(),j.creator(),j.source(),j.sha(),j.input(),j.status(),j.phase(),j.version(),j.seq(),
            j.createdAt(),j.reason(),j.reviewer(),j.reviewedAt(),j.comment(),j.expiredAt(),j.expiredAt()!=null?List.of():switch(j.status()){
                case "QUEUED","RUNNING" -> List.of("cancel");
                case "PENDING_REVIEW" -> List.of("download","review");
                case "ACCEPTED" -> List.of("download");
                case "REJECTED" -> List.of("download","redo");
                case "CANCELED","FAILED" -> List.of("redo");
                default -> List.of();
            });}
    }
    /** 按页读取任务中心及全局名额。 */
    @GetMapping("/tasks")
    Mono<Store.Page> list(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,
            @RequestParam(defaultValue="all") String view,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="") String agent){
        return AccessPolicy.current().flatMap(a->store.list(page,size,a,view,status,agent));
    }
    /** 优先重放已有请求，首次提交才解析分支并入队。 */
    @PostMapping("/tasks")
    Mono<ResponseEntity<View>> create(@RequestBody Command input){
        return Mono.using(()->{
            long stamp=repos.references.tryReadLock();
            if(stamp==0)throw new Failure(503,"MAINTENANCE");
            return stamp;
        },stamp->submit(input),repos.references::unlockRead);
    }

    /** 在保护引用的读锁内复查授权，直到入队事务结束。 */
    private Mono<ResponseEntity<View>> submit(Command input){
        if(runner.frozen())return Mono.error(new Failure(503,"MAINTENANCE"));
        Command c=input.validate();
        Repo repo=repos.allowed(c);
        return AccessPolicy.current().flatMap(actor->AccessPolicy.requireRepo(store,actor,c.repoId()))
            .flatMap(a->store.replay(c,a.id()).switchIfEmpty(Mono.defer(()->{
            if(!runner.ready) return Mono.error(new Failure(503,"RECOVERING"));
            if(!model.ready()) return Mono.error(new Failure(503,"KEY_REQUIRED"));
            if(c.sourceTaskId()!=null)return AccessPolicy.authorized(store,Long.parseLong(c.sourceTaskId()))
                .flatMap(old->{
                    if(old.expiredAt()!=null)return Mono.error(new Failure(410,"EXPIRED"));
                    Command original=old.input();
                    if(!Set.of("FAILED","CANCELED","REJECTED").contains(old.status()))
                        return Mono.error(new Failure(409,"STATE_CONFLICT"));
                    Failure.require(!c.requestId().equals(original.requestId())&&original.repoId().equals(c.repoId())
                        &&old.source().equals(repo.source())&&original.branch().equals(c.branch())
                        &&Objects.equals(original.file(),c.file())&&original.scope().equals(c.scope()),"INVALID_SOURCE");
                    return repos.retained(c,old.sha()).flatMap(sha->enqueue(c,repo,sha,a));
                });
            return repos.resolve(c).flatMap(sha->enqueue(c,repo,sha,a));
        }))).map(result->ResponseEntity.status(result.fresh()?201:200).body(new View(result.job())));
    }
    /** Git 抓取完成后复查仓库权限再入队。 */
    Mono<Created> enqueue(Command c,Repo repo,String sha,Actor actor){
        Mono<Created> create=store.create(c,repo.source(),sha,actor.id());
        if(c.sourceTaskId()!=null){
            // 远端复核可能耗时，重做前再锁定来源，防止其在抓取期间过期。
            create=store.db.sql("select expired_at is null from tasks where id=:id for share")
                .bind("id",Long.parseLong(c.sourceTaskId())).map(r->r.get(0,Boolean.class)).one()
                .filter(Boolean::booleanValue).switchIfEmpty(Mono.error(new Failure(410,"EXPIRED")))
                .then(create).as(store.tx::transactional);
        }
        return guarded(actor,c.repoId(),create);
    }

    /** 写入时与撤权操作锁定同一成员行，确保检查和提交之间权限不变。 */
    <T> Mono<T> guarded(Actor actor,String repo,Mono<T> operation){
        if(actor.admin())return operation;
        return store.db.sql("select 1 from users where id=:id and enabled and epoch=:epoch for share")
            .bind("id",actor.id()).bind("epoch",actor.epoch()).map(r->true).one()
            .switchIfEmpty(Mono.error(new Failure(403,"FORBIDDEN")))
            .then(AccessPolicy.requireRepo(store,actor,repo)).then(operation).as(store.tx::transactional);
    }

    /** 按会话身份查询任务快照。 */
    @GetMapping("/tasks/{id}")
    Mono<View> detail(@PathVariable long id){return AccessPolicy.authorized(store,id).map(View::new);}

    /** 取消请求提交后由执行器独立完成清理。 */
    @PostMapping("/tasks/{id}/cancel")
    Mono<View> cancel(@PathVariable long id){
        return AccessPolicy.authorized(store,id).flatMap(j->AccessPolicy.current()
            .flatMap(a->guarded(a,j.input().repoId(),store.cancel(id)))).map(View::new);
    }

    /** 授权完成后才开始回放，停用账号主动结束已打开的连接。 */
    @GetMapping(value="/tasks/{id}/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    Flux<ServerSentEvent<Event>> stream(@PathVariable long id,org.springframework.web.server.WebSession session,
            @RequestHeader(value="Last-Event-ID",defaultValue="0") long cursor){
        return AccessPolicy.authorized(store,id).flatMapMany(job->AccessPolicy.current()
            .flatMapMany(a->events(id,cursor,AccessPolicy.permitted(store,a,job.input().repoId())).takeUntilOther(AccessPolicy.revoked(store,session,a,job.input().repoId())))
                .doOnSubscribe(s->subscribers.incrementAndGet()).doFinally(signal->subscribers.decrementAndGet()));
    }

    /** 按游标分批发送已提交事件，空闲发送心跳，读到终态后关闭。 */
    Flux<ServerSentEvent<Event>> events(long id,long cursor){
        return events(id,cursor,Mono.just(true));
    }

    /** 对每批即将发送的事件复查权限，撤权后不再发送缓存内容。 */
    Flux<ServerSentEvent<Event>> events(long id,long cursor,Mono<Boolean> permission){
        Failure.require(cursor>=0,"INVALID_CURSOR");
        return store.get(id).flatMapMany(initial->{
            AtomicLong position=new AtomicLong(cursor),last=new AtomicLong(System.nanoTime());
            AtomicBoolean closed=new AtomicBoolean();
            return Flux.defer(()->store.events(id,position.get()).collectList().flatMapMany(batch->permission.flatMapMany(ok->{
                if(!ok){
                    closed.set(true);
                    return Flux.empty();
                }
                if(!batch.isEmpty()){
                    last.set(System.nanoTime());
                    return Flux.fromIterable(batch).map(e->{
                        position.set(e.seq());
                        return ServerSentEvent.builder(e).event(e.type()).id(""+e.seq()).build();
                    });
                }
                return store.get(id).flatMapMany(j->{
                    if(j.settled() && position.get()>=j.seq()){
                        closed.set(true);
                        return Flux.just(ServerSentEvent.<Event>builder().event("end")
                            .data(new Event(""+id,j.seq(),j.attempt(),1,"end",j.status(),Instant.now(),null)).build());
                    }
                    if(System.nanoTime()-last.get()>=15000000000L){
                        last.set(System.nanoTime());
                        return Flux.just(ServerSentEvent.<Event>builder().comment("heartbeat").build());
                    }
                    return Mono.delay(Duration.ofMillis(500)).thenMany(Flux.<ServerSentEvent<Event>>empty());
                });
            }))).repeat(()->!closed.get());
        });
    }
    /** 先校验当前归属和仓库权限，防止用过期状态探测别人的任务。 */
    Mono<Job> available(long id){
        return AccessPolicy.authorized(store,id).flatMap(j->j.expiredAt()==null?Mono.just(j):
            Mono.error(new Failure(410,"EXPIRED")));
    }
    /** 新客户端同时获取文件统计与补丁，保留原有纯文本下载契约。 */
    @GetMapping(value="/tasks/{id}/diff",params="format=json")
    Mono<Map<String,Object>> preview(@PathVariable long id){return available(id).flatMap(j->store.preview(id));}

    /** 以文本预览补丁或返回下载附件。 */
    @GetMapping("/tasks/{id}/diff")
    Mono<ResponseEntity<String>> diff(@PathVariable long id,@RequestParam(defaultValue="false") boolean download){
        return available(id).flatMap(j->store.diff(id))
            .flatMap(patch->download?store.audit("DOWNLOAD",id,null,null).thenReturn(patch):Mono.just(patch)).map(patch->{
            var response=ResponseEntity.ok().contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"));
            if(download) response.header("Content-Disposition","attachment; filename=task-"+id+".patch");
            return response.body(patch);
        });
    }
    record Review(String decision,String comment){}
    /** 提交一次性验收决定。 */
    @PostMapping("/tasks/{id}/review")
    Mono<ResponseEntity<?>> review(@PathVariable long id,@RequestBody Review r){
        return AccessPolicy.authorized(store,id).flatMap(j->AccessPolicy.current()
            .flatMap(a->guarded(a,j.input().repoId(),store.review(id,r.decision(),r.comment(),a.username()))))
            .<ResponseEntity<?>>map(j->ResponseEntity.ok(new View(j)))
            .onErrorResume(Failure.class,e->e.status==409?AccessPolicy.authorized(store,id).map(j->ResponseEntity.status(409)
                .body(Map.of("code","STATE_CONFLICT","message","该任务已不在待验收状态","task",new View(j)))):Mono.error(e));
    }
    /** 把内部异常转换成不含敏感细节的错误响应。 */
    @ExceptionHandler(Exception.class)
    ResponseEntity<Map<String,String>> error(Exception e){
        Failure f;
        if(e instanceof Failure failure) f=failure;
        else if(e instanceof ServerWebInputException) f=new Failure("INVALID_INPUT");
        else {
            // 仅输出异常类型，异常正文、堆栈和请求内容可能包含连接参数或模型会话。
            var root=org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e);
            boolean unavailable=e instanceof org.springframework.dao.DataAccessResourceFailureException
                || e instanceof org.springframework.dao.TransientDataAccessException
                || e instanceof org.springframework.transaction.CannotCreateTransactionException
                || root instanceof java.io.IOException || root instanceof java.util.concurrent.TimeoutException;
            f=unavailable?new Failure(503,"UNAVAILABLE"):new Failure(500,"INTERNAL_ERROR");
            org.slf4j.LoggerFactory.getLogger(Api.class).error("请求失败 code={} type={} cause={}",
                f.getMessage(),e.getClass().getName(),root.getClass().getName());
        }
        String message=switch(f.getMessage()){
            case "EXPIRED" -> "任务产物已过期，不能下载或复制重做";
            case "MAINTENANCE" -> "维护期间暂停提交和重做";
            case "BASE_UNAVAILABLE" -> "原始提交不可用，无法复制重做";
            case "INVALID_SOURCE" -> "请沿用原任务的仓库、分支和范围，并使用新请求号";
            case "FORBIDDEN" -> "无权访问此任务";
            case "INVALID_TITLE" -> "标题须为 1 到 80 字";
            case "INVALID_PAGE" -> "页码从 1 开始，每页可显示 1 到 100 条任务";
            case "REQUEST_CONFLICT" -> "该请求号已用于其他任务内容";
            case "FETCH_FAILED" -> "无法读取指定仓库或分支";
            case "KEY_REQUIRED" -> "请配置 ZHIPU_API_KEY 后重启服务";
            case "STATE_CONFLICT" -> "任务状态已变化，请刷新";
            case "INVALID_REVIEW" -> "驳回时请填写原因，最多 1000 字";
            case "NOT_FOUND" -> "未找到任务";
            case "INTERNAL_ERROR" -> "服务内部错误，请查看服务端日志";
            case "UNAVAILABLE" -> "服务暂时不可用";
            default -> "请求未完成，请检查输入与配置";
        };
        return ResponseEntity.status(f.status).body(Map.of("code",f.getMessage(),"message",message));
    }
}

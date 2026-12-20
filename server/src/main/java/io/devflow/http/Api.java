/** 提供 v1 任务、事件流和补丁验收接口。 */
package io.devflow.http;
import io.devflow.domain.Actor;
import io.devflow.domain.Command;
import io.devflow.domain.Created;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.git.Repo;
import io.devflow.git.Repositories;
import io.devflow.identity.AccessPolicy;
import io.devflow.model.GlmClient;
import io.devflow.model.ModelClient;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.*;

@RestController
@RequestMapping("/api/v1")
public class Api {
    public final Store store;
    public final Repositories repos;
    public final Runner runner;
    public final ModelClient model;
    /** 注入持久化、仓库、调度及模型服务。 */
    public Api(Store store,Repositories repos,Runner runner,ModelClient model){
        this.store=store;this.repos=repos;this.runner=runner;this.model=model;
    }
    /** 仅暴露允许用户选择和查看的配置。 */
    @GetMapping("/options")
    public Mono<Map<String,Object>> options(){
        return AccessPolicy.current().flatMap(a->Flux.fromIterable(repos.sources.keySet())
            .filterWhen(repo->AccessPolicy.permitted(store,a,repo.repoId())).collectList()
            .map(visible->Map.<String,Object>of("v",1,"user",a.username(),"admin",a.admin(),"repositories",visible,
            "agent","builtin","model",GlmClient.MODEL,"thinking",true,"configured",model.ready(),"codex",runner.codex!=null&&runner.codex.enabled(),
            "reviewers",runner.reviews==null?List.of():runner.reviews.choices())));
    }

    public record Toggle(boolean enabled){}

    /** 管理员只能启用部署时已核验的镜像，重启后默认关闭。 */
    @PatchMapping("/admin/agents/codex")
    public Mono<Map<String,Boolean>> toggleCodex(@RequestBody Toggle change){
        if(change.enabled()&&!runner.codex.ready())throw new Failure(409,"AGENT_UNVERIFIED");
        return store.audit(change.enabled()?"ENABLE_CODEX":"DISABLE_CODEX",null,null,null)
            .then(Mono.fromSupplier(()->Map.of("enabled",runner.codex.toggle(change.enabled()))));
    }

    public record View(String id,String creator,String source,String sha,Command input,String status,String phase,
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
    public Mono<Store.Page> list(@RequestParam(defaultValue="1") int page,@RequestParam(defaultValue="10") int size,
            @RequestParam(defaultValue="all") String view,@RequestParam(defaultValue="") String status,
            @RequestParam(defaultValue="") String agent){
        return AccessPolicy.current().flatMap(a->store.list(page,size,a,view,status,agent));
    }
    /** 优先重放已有请求，首次提交才解析分支并入队。 */
    @PostMapping("/tasks")
    public Mono<ResponseEntity<View>> create(@RequestBody Command input){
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
            if(c.reviewAgent()!=null&&(runner.reviews==null||!runner.reviews.choices().contains(c.reviewAgent())))
                return Mono.error(new Failure(403,"AGENT_DISABLED"));
            if("codex".equals(c.agent())){
                if(runner.codex==null||!runner.codex.enabled())return Mono.error(new Failure(403,"AGENT_DISABLED"));
            }else if(!model.ready()) return Mono.error(new Failure(503,"KEY_REQUIRED"));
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
    public Mono<Created> enqueue(Command c,Repo repo,String sha,Actor actor){
        Mono<Created> create=store.create(c,repo.source(),sha,actor.id());
        if(c.sourceTaskId()!=null){
            // 远端复核可能耗时，重做前再锁定来源，防止其在抓取期间过期。
            create=store.db.sql("select expired_at is null from tasks where id=:id for share")
                .bind("id",Long.parseLong(c.sourceTaskId())).map(r->r.get(0,Boolean.class)).one()
                .filter(Boolean::booleanValue).switchIfEmpty(Mono.error(new Failure(410,"EXPIRED")))
                .then(create).as(store.tx::transactional);
        }
        return guarded(store,actor,c.repoId(),create);
    }

    /** 写入时与撤权操作锁定同一成员行，确保检查和提交之间权限不变。 */
    public static <T> Mono<T> guarded(Store store,Actor actor,String repo,Mono<T> operation){
        if(actor.admin())return operation;
        return store.db.sql("select 1 from users where id=:id and enabled and epoch=:epoch for share")
            .bind("id",actor.id()).bind("epoch",actor.epoch()).map(r->true).one()
            .switchIfEmpty(Mono.error(new Failure(403,"FORBIDDEN")))
            .then(AccessPolicy.requireRepo(store,actor,repo)).then(operation).as(store.tx::transactional);
    }

    /** 按会话身份查询任务快照。 */
    @GetMapping("/tasks/{id}")
    public Mono<View> detail(@PathVariable long id){return AccessPolicy.authorized(store,id).map(View::new);}

    /** 取消请求提交后由执行器独立完成清理。 */
    @PostMapping("/tasks/{id}/cancel")
    public Mono<View> cancel(@PathVariable long id){
        return AccessPolicy.authorized(store,id).flatMap(j->AccessPolicy.current()
            .flatMap(a->guarded(store,a,j.input().repoId(),store.cancel(id)))).map(View::new);
    }

}

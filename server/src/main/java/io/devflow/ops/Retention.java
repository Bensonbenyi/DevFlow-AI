/** 在单实例中分批过期终态产物，数据库提交后再确认 Git 引用回收。 */
package io.devflow.ops;
import io.devflow.domain.Failure;
import io.devflow.git.Repositories;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;

import java.nio.file.Files;
import java.time.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;

@Component
public class Retention {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(Retention.class);
    public final Runner runner;
    public final Store store;
    public final Clock clock;
    public final int days,auditDays,retries;
    public final boolean enabled;

    /** 清理默认关闭，显式启用时不接受零保留期或无限重试。 */
    public Retention(Runner runner,Clock clock,@Value("${devflow.retention.enabled:false}") boolean enabled,
              @Value("${devflow.retention.days:7}") int days,@Value("${devflow.retention.audit-days:30}") int auditDays,
              @Value("${devflow.retention.retries:2}") int retries){
        this.runner=runner;this.store=runner.store;this.clock=clock;this.enabled=enabled;
        if(days<1||auditDays<1||retries<0||retries>10)throw new IllegalArgumentException("保留期或重试次数无效");
        this.days=days;this.auditDays=auditDays;this.retries=retries;
    }

    /** 每轮限量，失败延迟重试，下次扫描仍从数据库读取未完成的引用。 */
    @Scheduled(fixedDelayString="${devflow.retention.interval-ms:3600000}")
    public Mono<Void> scheduled(){
        return Mono.defer(()->enabled&&runner.scheduler()&&runner.ready?sweep():Mono.empty())
            .retryWhen(Retry.fixedDelay(retries,Duration.ofSeconds(2)))
            .onErrorResume(e->{
                LOG.warn("清理批次未完成，下一轮重试 type={}",e.getClass().getSimpleName());
                return Mono.empty();
            });
    }

    /** 先处理数据库，毫秒级单任务事务不跨 Git 进程，待验收任务始终排除。 */
    public Mono<Void> sweep(){
        return Mono.defer(()->{
            if(runner.frozen())return Mono.empty();
            var now=clock.instant();
            var cutoff=now.minus(Duration.ofDays(days));
            return store.db.sql("""
                select id from tasks where expired_at is null
                and status in ('ACCEPTED','REJECTED','FAILED','CANCELED')
                and coalesce(reviewed_at,finished_at)<=:cutoff order by coalesce(reviewed_at,finished_at),id limit 50
                """).bind("cutoff",cutoff).map(r->r.get(0,Long.class)).all().collectList()
                .flatMapMany(reactor.core.publisher.Flux::fromIterable)
                .concatMap(id->runner.frozen()?Mono.empty():store.db.sql("select expire_task(:id,:cut,:now)")
                    .bind("id",id).bind("cut",cutoff).bind("now",now).then())
                .then(Mono.defer(()->runner.frozen()?Mono.empty():store.db.sql("select expire_audits(:cut)")
                    .bind("cut",now.minus(Duration.ofDays(auditDays))).then()))
                .then(Mono.defer(this::references));
        });
    }

    public record Ref(long id,String repo,String sha){}
    /** 同批中单个仓库失败不阻塞其他引用，失败项仍保留待检查标记。 */
    private Mono<Void> references(){
        return store.db.sql("""
            select id,repo_id,sha from tasks where expired_at is not null and not ref_checked order by id limit 50
            """).map(r->new Ref(r.get(0,Long.class),r.get(1,String.class),r.get(2,String.class)))
            .all().collectList().flatMapMany(reactor.core.publisher.Flux::fromIterable)
            .concatMapDelayError(ref->check(ref).doOnError(e->LOG.warn("保护引用待重试 task={} type={}",
                ref.id(),e.getClass().getSimpleName())),1).then();
    }

    /** 提交在途时推迟删除，共用 SHA 的最后一个任务过期后才允许删除。 */
    private Mono<Void> check(Ref ref){
        var lock=runner.repos.references;
        return Mono.using(lock::tryWriteLock,stamp->{
            if(stamp==0||runner.frozen())return Mono.empty();
            return store.db.sql("""
                select exists(select from tasks where repo_id=:repo and sha=:sha and expired_at is null)
                """).bind("repo",ref.repo()).bind("sha",ref.sha()).map(r->r.get(0,Boolean.class)).one()
                .flatMap(shared->shared?Mono.just(true):
                    Mono.fromCallable(()->release(ref)).subscribeOn(Repositories.IO))
                .flatMap(done->!done?Mono.empty():store.db.sql("update tasks set ref_checked=true where id=:id")
                    .bind("id",ref.id()).then());
        },stamp->{if(stamp!=0)lock.unlockWrite(stamp);});
    }

    /** 只删除仍指向原始 SHA 的保护引用，不移除仓库、分支或其他任务的对象。 */
    private boolean release(Ref ref)throws Exception{
        if(runner.frozen())return false;
        if(!ref.repo().matches("[a-zA-Z0-9_-]+")||!ref.sha().matches("[a-f0-9]{40}"))
            throw new Failure("INVALID_REFERENCE");
        var dir=runner.repos.cache(ref.repo());
        String name="refs/keep/"+ref.sha();
        if(Files.notExists(dir))return true;
        String actual=Repositories.git(dir,"for-each-ref","--format=%(objectname)",name).strip();
        if(actual.isEmpty())return true;
        if(!actual.equals(ref.sha()))throw new Failure("REFERENCE_CHANGED");
        if(runner.frozen())return false;
        Repositories.git(dir,"update-ref","-d",name,ref.sha());
        return true;
    }
}

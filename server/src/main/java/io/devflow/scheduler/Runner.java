/** 从数据库领取已提交任务，在独立容器执行并结算。 */
package io.devflow.scheduler;
import io.devflow.agent.AgentAdapter;
import io.devflow.agent.AgentResult;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.git.Repositories;
import io.devflow.task.Store;
import io.devflow.worker.ContainerSession;
import io.devflow.worker.ExecutionWorkspace;
import io.devflow.worker.WorkerRuntime;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import static io.devflow.git.Repositories.*;

@Component
public class Runner implements ExecutionRunner {
    public final Store store;
    public final Repositories repos;
    public final AgentAdapter agent;
    @org.springframework.beans.factory.annotation.Autowired
    public io.devflow.agent.CodexAdapter codex;
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(Runner.class);
    public final WorkerRuntime runtime;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public RabbitDispatch rabbit;
    @org.springframework.beans.factory.annotation.Autowired
    public io.devflow.agent.ReviewFlow reviews;
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    public io.devflow.remote.RemoteRunner remote;
    public volatile boolean ready;
    @org.springframework.beans.factory.annotation.Value("${devflow.maintenance:false}")
    public boolean maintenance;
    @org.springframework.beans.factory.annotation.Value("${devflow.pause-scheduling:false}")
    public boolean pauseScheduling;

    @org.springframework.beans.factory.annotation.Value("${devflow.shared-session:false}")
    private boolean shared;
    @org.springframework.beans.factory.annotation.Value("${devflow.scheduler-id:}")
    private String schedulerId="";

    /** 共享部署必须显式指定唯一的调度实例，其他实例也跳过启动恢复和清理。 */
    public boolean scheduler(){
        return schedulerId.isBlank()?!shared:runtime.instance.equals(schedulerId);
    }

    /** 备份窗口不再领取新任务，已经运行的任务仍能正常结算。 */
    public boolean frozen(){return maintenance || Files.exists(repos.root.resolve(".backup"));}
    @org.springframework.beans.factory.annotation.Value("${devflow.timeout-seconds:300}")
    public long timeoutSeconds=300;
    /** 注入仓库、存储和 Agent 适配器。 */
    public Runner(Store store,Repositories repos,
                  @org.springframework.beans.factory.annotation.Qualifier("builtinAgentAdapter") AgentAdapter agent,WorkerRuntime runtime){
        this.runtime=runtime;
        this.store=store;this.repos=repos;this.agent=agent;
    }

    /** 首次轮询处理遗留任务，以后等待本轮结算结束再查名额。 */
    @Scheduled(fixedDelayString="#{${devflow.rabbit.enabled:false} ? 200 : 1000}")
    public Mono<Void> tick(){
        return Mono.defer(()->!scheduler()?Mono.<Void>fromRunnable(()->ready=true):frozen()?Mono.<Void>empty():ready?
            (pauseScheduling?Mono.<Void>empty():(rabbit==null?store.claim():rabbit.claim()).flatMap(this::run)):
            recover().then(Mono.fromRunnable(()->ready=true)))
            .onErrorResume(error->{
                LOG.warn("调度暂不可用 stage={} type={}",ready?"CLAIM":"RECOVER",category(error));
                return Mono.empty();
            });
    }
    /** 先检查本实例全部带标签容器，按完整名称和代次复核后才清理。 */
    private Mono<Void> recover(){
        if(runtime.imageId.isEmpty())return store.active().flatMap(this::interrupt);
        return Mono.fromCallable(()->ContainerSession.docker("ps","-a","--format","{{.Names}}",
            "--filter=label=devflow.instance="+runtime.instance)).subscribeOn(IO)
            .flatMapMany(names->reactor.core.publisher.Flux.fromStream(names.lines()))
            .filter(name->name.matches("devflow-"+runtime.instance+"-[0-9]+-[0-9]+"))
            .concatMap(name->{
                String[] parts=name.substring(runtime.instance.length()+9).split("-");
                long id=Long.parseLong(parts[0]);
                int attempt=Integer.parseInt(parts[1]);
                return new ContainerSession(runtime,id,attempt).cleanup()
                    .then(cleanup(repos.root.resolve("work").resolve(id+"-"+attempt)));
            }).then(store.active().flatMap(this::interrupt));
    }
    /** 兼容升级前尚未回收的 I02 本机临时目录。 */
    public Path directory(Job j){return repos.root.resolve("work").resolve(j.id()+"-"+j.attempt());}
    /** 启动时清理遗留工作区，保留已记录的停止原因。 */
    public Mono<Void> interrupt(Job j){
        Mono<Void> confirmation=remote!=null?remote.recover(j):store.db.sql(
            "select 1 from execution_leases where task_id=:id and attempt=:a and stopped_at is null")
            .bind("id",j.id()).bind("a",j.attempt()).map(r->1).one()
            .flatMap(ignore->Mono.error(new Failure("NODE_REQUIRED")));
        Mono<Void> local=runtime.imageId.isEmpty()?Mono.empty():new ContainerSession(runtime,j.id(),j.attempt()).cleanup();
        return confirmation.then(local).then(cleanup(directory(j))).then(store.settle(j,null,j.reason()==null?"INTERRUPTED":j.reason()));
    }
    /** 不跟随链接，清理失败时保留名额并重试。 */
    public static Mono<Void> cleanup(Path dir){
        return Mono.<Void>fromRunnable(()->{
            try{
                if(Files.exists(dir,LinkOption.NOFOLLOW_LINKS)){
                    List<Path> files;
                    try(var paths=Files.walk(dir)){files=paths.sorted(Comparator.reverseOrder()).toList();}
                    for(Path path:files){
                        if(java.io.File.separatorChar=='\\'&&Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS))
                            Files.setAttribute(path,"dos:readonly",false,LinkOption.NOFOLLOW_LINKS);
                        Files.deleteIfExists(path);
                    }
                }
            }catch(Exception e){throw new Failure("CLEANUP_FAILED");}
        }).subscribeOn(IO).retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)));
    }
    public record Result(String patch,String error,io.devflow.agent.ReviewReport review){
        /** 未编排的任务及失败结果没有独立审查意见。 */
        public Result(String patch,String error){this(patch,error,null);}
    }
    /** 按剩余总时限准备、编辑和检查文件，清理成功后才发布。 */
    public Mono<Void> run(Job j){
        if(j.input().reviewAgent()!=null&&!reviews.choices().contains(j.input().reviewAgent()))
            return finish(j,new Result(null,"AGENT_DISABLED"),Mono.empty());
        if(remote!=null&&"builtin".equals(j.input().agent()))return remote.run(j);
        return execute(j,new ContainerSession(runtime,j.id(),j.attempt()));
    }
    /** 控制面保留模型、取消、校验及唯一发布路径，工作区可由远端代理提供。 */
    public Mono<Void> execute(Job j,ExecutionWorkspace workspace){
        LOG.info("任务领取 task={} attempt={} stage=PREPARE",j.id(),j.attempt());
        var isolated="codex".equals(j.input().reviewAgent())?new ContainerSession(runtime,j.id(),j.attempt()):null;
        Mono<Void> release=workspace.cleanup().cache();
        Mono<Void> cleanup=isolated==null?release:release.then(isolated.cleanup());
        Duration remaining=Duration.between(Instant.now(),j.startedAt().plusSeconds(timeoutSeconds));
        Mono<Result> execution=Mono.fromCallable(()->{
            if(j.input().directory())repos.allowed(j.input());
            var files=snapshot(repos.cache(j.input().repoId()),j.sha(),j.input());
            if("builtin".equals(j.input().agent()))workspace.prepare(files,j.input().directory());
            return files;
        }).subscribeOn(IO).onErrorMap(e->!(e instanceof Failure f&&"INTERRUPTED".equals(f.getMessage())),e->new Failure("PREPARE_FAILED"))
            .flatMap(files->store.event(j,"phase","EDIT")
                .then(Mono.defer(()->switch(j.input().agent()){
                    case "builtin" -> agent.run(j,workspace,call->store.event(j,"log",call.summary(),call));
                    case "codex" -> store.event(j,"phase","Codex CLI 0.179.0 / gpt-5.4-mini")
                        .then(codex.run(j,new io.devflow.agent.CodexAdapter.Input((ContainerSession)workspace,files),
                            call->store.event(j,"log","Codex CLI 0.179.0 / "+call.outcome(),call)));
                    default -> Mono.error(new Failure("UNKNOWN_AGENT"));
                }))
                .flatMap(result->collect(j,workspace,files,result,1)))
            .flatMap(candidate->j.input().reviewAgent()==null?Mono.just(candidate):
                reviews.run(j,candidate.patch(),release,isolated).map(report->new Result(candidate.patch(),null,report)));
        // 以已提交的停止记录为信号，同时取消模型订阅和后续工具调用。
        Mono<Result> canceled=reactor.core.publisher.Flux.interval(Duration.ZERO,Duration.ofMillis(200))
            .onBackpressureDrop().concatMap(t->store.get(j.id()),1)
            .filter(active->active.attempt()==j.attempt()&&active.status().equals("STOPPING"))
            .next().map(active->new Result(null,active.reason()));
        return Mono.firstWithSignal(canceled,workspace.watch().then(Mono.<Result>never()),(remaining.isNegative()?Mono.<Result>error(new Failure("TIMEOUT")):execution.timeout(remaining)))
            .onErrorResume(e->Mono.just(new Result(null,e instanceof Failure?e.getMessage():e instanceof TimeoutException?"TIMEOUT":"AGENT_FAILED")))
            .flatMap(result->finish(j,result,cleanup))
            .doOnCancel(()->cleanup.subscribe());
    }

    @org.springframework.beans.factory.annotation.Value("${devflow.verify.greeting:false}")
    public boolean verifyGreeting;

    /** 只对示例仓库的单文件任务启动预置测试，按最终补丁摘要区分两次结果。 */
    private Mono<Result> collect(Job j,ExecutionWorkspace workspace,Map<String,String> files,AgentResult result,int round){
        return store.event(j,"phase","CHECK").then(Mono.fromCallable(workspace::collect).subscribeOn(IO)
            .onErrorMap(e->!(e instanceof Failure),e->new Failure("ARTIFACT_FAILED"))).flatMap(patch->{
            var candidate=new Result(patch,null);
            if(!verifyGreeting||!repos.demo||!"greeting-demo".equals(j.input().repoId())||
                !"Greeting.java".equals(j.input().file())||!"builtin".equals(j.input().agent()))return Mono.just(candidate);
            return Mono.fromCallable(()->{
                long start=System.nanoTime();
                String status=workspace.next(files,patch,true);
                long elapsed=(System.nanoTime()-start)/1_000_000;
                String digest=HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256")
                    .digest(patch.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
                return Map.entry(status,"VERIFY "+status+" round="+round+" "+elapsed+"ms base="+j.sha()+
                    " image="+workspace.image(runtime.imageId)+" patch="+digest);
            }).subscribeOn(IO).flatMap(evidence->store.event(j,"phase",evidence.getValue()).then(Mono.defer(()->{
                if(round==2||"PASS".equals(evidence.getKey()))return Mono.just(candidate);
                return Mono.fromCallable(()->workspace.next(files,patch,false)).subscribeOn(IO)
                    .then(result.repair().apply(evidence.getKey()))
                    .then(Mono.defer(()->collect(j,workspace,files,result,2)));
            })));
        });
    }

    /** 清理和停止记录互不等待。即使写库报错也必须等清理结束，且两者成功才允许结算。 */
    public Mono<Void> finish(Job j,Result result,Mono<Void> cleanup){
        if(result.error()!=null)LOG.warn("执行异常 task={} attempt={} stage=EXECUTE reason={}",
            j.id(),j.attempt(),result.error().matches("[A-Z_]{1,40}")?result.error():"UNKNOWN");
        Mono<Job> state="TIMEOUT".equals(result.error())?stop(j):Mono.just(j);
        return Mono.zipDelayError(cleanup.thenReturn(true),state)
            .flatMap(pair->{
                Job current=pair.getT2();
                return settle(current,current.reason()==null?result:new Result(null,current.reason()));
            })
            .onErrorResume(error->{
                // 保留名额，避免把未知的数据库或清理状态当作已完成。日志不记录异常正文。
                LOG.error("任务结算中止 task={} attempt={} type={}，请核对名额和任务状态",
                    j.id(),j.attempt(),category(error));
                return Mono.empty();
            });
    }

    /** 只接受同一代仍持有名额的任务，提交回执丢失时不得重复发布。 */
    private Mono<Job> owner(Job j){
        return store.active().filter(active->active.id()==j.id()&&active.attempt()==j.attempt())
            .switchIfEmpty(Mono.defer(()->{
                LOG.info("当前代次已不持有名额 task={} attempt={}，跳过重复写入",j.id(),j.attempt());
                return Mono.empty();
            }));
    }

    /** 停止事务可能已提交，重试时先读回状态，避免重复写入停止事件。 */
    private Mono<Job> stop(Job j){
        return Mono.defer(()->store.stopping(j)).onErrorResume(error->{
            LOG.warn("停止记录待核对 task={} attempt={} type={}",j.id(),j.attempt(),category(error));
            return Mono.defer(()->owner(j)).flatMap(active->{
                if("STOPPING".equals(active.status()))return Mono.just(active);
                if(!"RUNNING".equals(active.status()))return Mono.error(new Failure("STATE_CONFLICT"));
                if(temporary(error))return store.stopping(active);
                return Mono.error(error);
            }).retryWhen(databaseRetry(j,"STOPPING"));
        });
    }

    /** 保存产物失败后只结算失败原因。已失去名额时结束，有状态冲突时禁止覆盖。 */
    private Mono<Void> settle(Job j,Result result){
        return Mono.defer(()->result.review()==null?store.settle(j,result.patch(),result.error()):store.settle(j,result.patch(),result.error(),result.review())).onErrorResume(error->{
            LOG.warn("结算待核对 task={} attempt={} type={}",j.id(),j.attempt(),category(error));
            return Mono.defer(()->owner(j)).flatMap(active->{
                // 成功回调与停止并发时丢弃候选补丁。
                if("STOPPING".equals(active.status())&&"RUNNING".equals(j.status()))
                    return store.settle(active,null,active.reason());
                if(error instanceof Failure||!active.status().equals(j.status()))
                    return Mono.<Void>error(new Failure("STATE_CONFLICT"));
                String reason=result.error()==null?"ARTIFACT_FAILED":result.error();
                return store.settle(active,null,reason);
            }).retryWhen(databaseRetry(j,"SETTLE"));
        });
    }

    /** 只重试连接中断、超时及驱动明确标注的暂时性故障，每分钟最多提示一次持续重试。 */
    private Retry databaseRetry(Job j,String stage){
        return Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)).filter(Runner::temporary)
            .doBeforeRetry(signal->{
                if(signal.totalRetries()%30==0)
                    LOG.warn("数据库重试 task={} attempt={} stage={} count={} type={}",
                        j.id(),j.attempt(),stage,signal.totalRetries()+1,category(signal.failure()));
            });
    }

    /** 业务冲突、约束失败及程序错误不能按数据库断线处理。 */
    private static boolean temporary(Throwable e){
        return e instanceof org.springframework.dao.TransientDataAccessException
            ||e instanceof org.springframework.dao.DataAccessResourceFailureException
            ||e instanceof org.springframework.transaction.CannotCreateTransactionException
            ||e instanceof io.r2dbc.spi.R2dbcTransientException
            ||e instanceof TimeoutException||e instanceof java.io.IOException;
    }

    /** 仅输出固定冲突码或异常类名，禁止输入文本进入日志。 */
    private static String category(Throwable e){
        return e instanceof Failure&&"STATE_CONFLICT".equals(e.getMessage())?"STATE_CONFLICT":e.getClass().getSimpleName();
    }
}

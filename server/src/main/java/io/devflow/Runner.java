/** 从数据库领取已提交任务，在独立容器执行并结算。 */
package io.devflow;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.*;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.util.retry.Retry;
import static io.devflow.Repositories.*;

interface ExecutionRunner {
    /** 从固定提交执行一代任务，结算完成后才结束订阅。 */
    Mono<Void> run(Job job);
}

@Component
class Runner implements ExecutionRunner {
    final Store store;
    final Repositories repos;
    final AgentAdapter agent;
    @org.springframework.beans.factory.annotation.Value("${devflow.instance:local}")
    String instance="local";
    volatile boolean ready;
    /** 注入仓库、存储和 Agent 适配器。 */
    Runner(Store store,Repositories repos,AgentAdapter agent){
        this.store=store;this.repos=repos;this.agent=agent;
    }

    /** 首次轮询处理遗留任务，以后等待本轮结算结束再查名额。 */
    @Scheduled(fixedDelay=1000)
    public Mono<Void> tick(){
        return Mono.defer(()->ready?store.claim().flatMap(this::run):
            store.active().flatMap(this::interrupt).then(Mono.fromRunnable(()->ready=true)));
    }
    /** 兼容升级前尚未回收的 I02 本机临时目录。 */
    Path directory(Job j){return repos.root.resolve("work").resolve(j.id()+"-"+j.attempt());}
    /** 启动时清理遗留工作区，保留已记录的停止原因。 */
    Mono<Void> interrupt(Job j){
        return new ContainerSession(instance,j.id(),j.attempt()).cleanup().then(cleanup(directory(j))).then(store.settle(j,null,j.reason()==null?"INTERRUPTED":j.reason()));
    }
    /** 不跟随链接，清理失败时保留名额并重试。 */
    static Mono<Void> cleanup(Path dir){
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
    record Result(String patch,String error){}
    /** 按剩余总时限准备、编辑和检查文件，清理成功后才发布。 */
    public Mono<Void> run(Job j){
        var workspace=new ContainerSession(instance,j.id(),j.attempt());
        Duration remaining=Duration.between(Instant.now(),j.startedAt().plusSeconds(120));
        Mono<Result> execution=Mono.fromCallable(()->{
            String original=read(repos.cache(j.input().repoId()),j.sha(),j.input().file());
            workspace.prepare(j.input().file(),original);
            return original;
        }).subscribeOn(IO).onErrorMap(e->new Failure("PREPARE_FAILED"))
            .flatMap(original->store.event(j,"phase","EDIT")
                .then(agent.run(j,workspace,call->store.event(j,"log",call.summary(),call)))
                .then(store.event(j,"phase","CHECK"))
                .then(Mono.fromCallable(()->new Result(workspace.collect(),null))
                    .subscribeOn(IO).onErrorMap(e->!(e instanceof Failure),e->new Failure("ARTIFACT_FAILED"))));
        return (remaining.isNegative()?Mono.<Result>error(new Failure("TIMEOUT")):execution.timeout(remaining))
            .onErrorResume(e->Mono.just(new Result(null,e instanceof Failure?e.getMessage():e instanceof TimeoutException?"TIMEOUT":"AGENT_FAILED")))
            .flatMap(result->{
                Mono<Job> state="TIMEOUT".equals(result.error())?
                    store.stopping(j).retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2))
                        .filter(e->!(e instanceof Failure))):Mono.just(j);
                return state.flatMap(current->workspace.cleanup()
                    .then(store.settle(current,result.patch(),result.error())
                    .onErrorResume(e->store.active().filter(active->active.id()==j.id()&&active.attempt()==j.attempt())
                        .flatMap(active->store.settle(active,null,result.error()==null?"ARTIFACT_FAILED":result.error()))
                        .retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2))))));
            });
    }
}

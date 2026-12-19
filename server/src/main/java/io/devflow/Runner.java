/** 从数据库领取已提交任务，在独立目录执行并结算。 */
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
    volatile boolean ready;
    /** 注入仓库、存储和 Agent 适配器。 */
    Runner(Store store,Repositories repos,AgentAdapter agent){
        this.store=store;this.repos=repos;this.agent=agent;
    }

    // Spring owns the subscription. Fixed delay waits for settlement before the next poll.
    /** 首次轮询处理遗留任务，以后等待本轮结算结束再查名额。 */
    @Scheduled(fixedDelay=400)
    public Mono<Void> tick(){
        return Mono.defer(()->ready?store.active().flatMap(j->"STOPPING".equals(j.status())?interrupt(j):run(j)):
            store.active().flatMap(this::interrupt).then(Mono.fromRunnable(()->ready=true)));
    }
    /** 按任务和执行代次隔离临时目录。 */
    Path directory(Job j){return repos.root.resolve("work").resolve(j.id()+"-"+j.attempt());}
    /** 启动时清理遗留工作区，保留已记录的停止原因。 */
    Mono<Void> interrupt(Job j){
        return cleanup(directory(j)).then(store.settle(j,null,j.reason()==null?"INTERRUPTED":j.reason()));
    }
    /** 不跟随链接，清理失败时保留名额并重试。 */
    static Mono<Void> cleanup(Path dir){
        return Mono.<Void>fromRunnable(()->{
            synchronized(dir){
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
            }
        }).subscribeOn(IO).retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)));
    }
    record Result(String patch,String error){}
    /** 按剩余总时限准备、编辑和检查文件，清理成功后才发布。 */
    public Mono<Void> run(Job j){
        Path dir=directory(j),file=dir.resolve(j.input().file());
        Duration remaining=Duration.between(Instant.now(),j.createdAt().plusSeconds(120));
        Mono<Result> execution=Mono.fromCallable(()->{
            synchronized(dir){
                String original=read(repos.cache(j.input().repoId()),j.sha(),j.input().file());
                Files.createDirectories(file.getParent());
                Files.writeString(file,original,StandardOpenOption.CREATE_NEW);
                git(dir,"init","--template=");
                git(dir,"add","--",j.input().file());
                return original;
            }
        }).subscribeOn(IO).onErrorMap(e->new Failure("PREPARE_FAILED"))
            .flatMap(original->store.event(j,"phase","EDIT")
                .then(agent.run(j,file,msg->store.event(j,"log",msg)))
                .then(store.event(j,"phase","CHECK"))
                .then(Mono.fromCallable(()->{
                    synchronized(dir){return new Result(patch(dir,file,original),null);}
                }).subscribeOn(IO).onErrorMap(e->!(e instanceof Failure),e->new Failure("ARTIFACT_FAILED"))));
        return (remaining.isNegative()?Mono.<Result>error(new Failure("TIMEOUT")):execution.timeout(remaining))
            .onErrorResume(e->Mono.just(new Result(null,e instanceof Failure?e.getMessage():e instanceof TimeoutException?"TIMEOUT":"AGENT_FAILED")))
            .flatMap(result->{
                Mono<Job> state="TIMEOUT".equals(result.error())?
                    store.stopping(j).retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2))
                        .filter(e->!(e instanceof Failure))):Mono.just(j);
                return state.flatMap(current->cleanup(dir)
                    .then(store.settle(current,result.patch(),result.error()))
                    .onErrorResume(e->store.active().filter(active->active.id()==j.id()&&active.attempt()==j.attempt())
                        .flatMap(active->store.settle(active,null,result.error()==null?"ARTIFACT_FAILED":result.error()))
                        .retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)))));
            });
    }
    /** 检查最终文件树，在还原的基准上验证统一补丁。 */
    static String patch(Path dir,Path file,String original)throws Exception{
        try(var paths=Files.walk(dir)){
            Failure.require(paths.filter(p->!p.startsWith(dir.resolve(".git"))).allMatch(p->
                !Files.isSymbolicLink(p)&&(p.equals(file)||Files.isDirectory(p)&&file.startsWith(p))),"DIFF_BLOCKED");
        }
        Failure.require(Files.isRegularFile(file)&&Files.size(file)<=32768,"DIFF_BLOCKED");
        Command.safe(Files.readString(file));
        String diff=git(dir,"diff","--no-ext-diff","--no-textconv","--","." );
        Failure.require(!diff.isBlank(),"NO_CHANGES");
        Command.safe(diff);
        Files.writeString(file,original);
        Files.writeString(dir.resolve(".git/change.patch"),diff);
        git(dir,"apply","--check",".git/change.patch");
        return diff;
    }
}

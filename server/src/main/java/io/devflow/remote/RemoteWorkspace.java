/** 远端文件工具代理，租约过期或网络中断后必须取得停止确认才能归还名额。 */
package io.devflow.remote;

import io.devflow.domain.*;
import io.devflow.task.Store;
import io.devflow.worker.*;
import io.devflow.scheduler.Runner;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import reactor.core.publisher.*;
import reactor.util.retry.Retry;
import static io.devflow.remote.Protocol.*;

final class RemoteWorkspace implements ExecutionWorkspace {
    private final Store store;
    private final RemoteRunner runner;
    private final String node;
    private final Key key;
    private final List<Action> actions=new ArrayList<>();
    private Map<String,String> baseline;
    private boolean directory;
    private volatile boolean prepared,closed;
    private int sequence;
    private String image;
    /** 验证记录使用实际执行节点的固定镜像。 */
    public String image(String fallback){return image;}

    /** 一次执行不切换节点及租约号。 */
    RemoteWorkspace(Store store,RemoteRunner runner,String node,Key key){
        this.store=store;this.runner=runner;this.node=node;this.key=key;
    }

    /** 仅在名额、代次、租约与状态均有效时续期，过期后不允许重新激活。 */
    private Mono<Void> renew(){
        return store.db.sql("""
            update execution_leases l set expires_at=clock_timestamp()+interval '12 seconds'
            from execution_slots s,tasks t where l.lease=:lease and l.stopped_at is null
              and l.expires_at>clock_timestamp() and s.task_id=l.task_id and s.attempt=l.attempt
              and t.id=s.task_id and t.attempt=s.attempt and t.status='RUNNING'
            """).bind("lease",key.lease()).fetch().rowsUpdated().filter(n->n==1)
            .switchIfEmpty(Mono.error(new Failure("INTERRUPTED"))).then();
    }

    /** 调用方在有界工作线程上执行同步工具，心跳与停止独立于工具线程。 */
    private String request(String op,Map<String,String> files,Action action,String patch){
        Failure.require(!closed,"INTERRUPTED");
        var f=new Frame(1,key,op,System.currentTimeMillis()+10000,++sequence,files,directory,action,patch);
        return renew().then(runner.send(node,f)).flatMap(reply->renew().thenReturn(reply)).block();
    }

    /** 只发送经过白名单、大小与敏感内容检查的文件。 */
    public void prepare(Map<String,String> files,boolean directory){
        this.directory=directory;
        baseline=Map.copyOf(files);
        image=request("prepare",files,null,null);
        Failure.require(image.matches("sha256:[0-9a-f]{64}"),"INTERRUPTED");
        prepared=true;
    }

    /** 工具帧剔除模型、会话与用量，保留动作供控制面独立核验。 */
    public String act(Action action){
        var clean=new Action(action.name(),action.args(),null,null);
        String result=request("action",null,clean,null);
        actions.add(clean);
        return result;
    }

    /** 预览同样独立复核，禁止远端插入模型未授权的内容。 */
    public String preview()throws Exception{return checked("preview");}

    /** 收集最终补丁。 */
    public String collect()throws Exception{return checked("collect");}

    /** 在无执行权限的受限文件工具中重放全部编辑，比对原始 Git 补丁字节。 */
    private String checked(String operation)throws Exception{
        String patch=request(operation,null,null,null);
        Path root=Files.createTempDirectory("devflow-check-");
        try{
            var check=new FileTools(root);
            check.prepare(baseline,directory);
            for(Action action:actions)check.act(action);
            Failure.require(patch.equals(check.collect()),"DIFF_BLOCKED");
            return patch;
        }finally{Runner.cleanup(root).block();}
    }

    /** 验证与修正仍使用同一代次和同一独占节点。 */
    public String next(Map<String,String> files,String patch,boolean verify){
        String result=request(verify?"verify":"repair",files,null,patch);
        Failure.require((verify?Set.of("PASS","CHECK_FAILED","COMPILE_FAILED"):Set.of("OK")).contains(result),"INTERRUPTED");
        return result;
    }

    /** 持续核验执行节点存活，任何超时都取消调用并进入停止确认流程。 */
    public Mono<Void> watch(){
        return Flux.interval(Duration.ofSeconds(2)).onBackpressureDrop().concatMap(i->{
            if(!prepared||closed)return Mono.empty();
            return renew().then(runner.send(node,new Frame(1,key,"heartbeat",System.currentTimeMillis()+10000,0,null,false,null,null)))
                .filter("LIVE"::equals).switchIfEmpty(Mono.error(new Failure("INTERRUPTED")));
        },1).then().onErrorResume(error->{
            // 回收实现容器时，已发出的心跳可能晚于停止回执，不能因此取消独立审查。
            return closed?Mono.never():Mono.error(new Failure("INTERRUPTED"));
        });
    }

    /** 远端停机没有应答时持续保留名额，重新连通后只允许清理。 */
    public Mono<Void> cleanup(){
        return Mono.defer(()->{
            closed=true;
            return runner.send(node,new Frame(1,key,"stop",0,0,null,false,null,null))
                .filter("STOPPED"::equals).switchIfEmpty(Mono.error(new Failure("INTERRUPTED")))
                .then(store.db.sql("update execution_leases set stopped_at=coalesce(stopped_at,clock_timestamp()) where lease=:lease")
                    .bind("lease",key.lease()).fetch().rowsUpdated().map(Store::one)).then();
        }).retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)).doBeforeRetry(signal->{
            if(signal.totalRetries()%30==0)org.slf4j.LoggerFactory.getLogger(RemoteWorkspace.class)
                .warn("等待执行节点确认停止 task={} attempt={}",key.task(),key.attempt());
        }));
    }
}

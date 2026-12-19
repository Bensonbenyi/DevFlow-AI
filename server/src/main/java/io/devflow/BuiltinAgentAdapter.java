/** 执行受限文件工具循环并限制调用预算和读写范围。 */
package io.devflow;

import java.time.*;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

interface AgentAdapter {
    /** 在指定工作文件上执行任务并等待事件落库。 */
    Mono<Void> run(Job j,ToolSession workspace,Function<ModelCall,Mono<Void>> events);
}

@Component
class BuiltinAgentAdapter implements AgentAdapter {
    static final java.util.Set<String> SINGLE=java.util.Set.of("read_file","replace_text","finish");
    static final java.util.Set<String> DIRECTORY=java.util.Set.of("read_file","replace_text","finish","list_files","search","create_file");
    final ModelClient model;
    /** 注入每次执行使用的模型客户端。 */
    BuiltinAgentAdapter(ModelClient model){this.model=model;}
    /** 为本次执行创建独立会话。 */
    public Mono<Void> run(Job j,ToolSession workspace,Function<ModelCall,Mono<Void>> events){
        var allowed=j.input().directory()?DIRECTORY:SINGLE;
        return Mono.defer(()->round(model.open(j.input()),action->{
            Failure.require(allowed.contains(action.name()),"TOOL_DENIED");
            return workspace.act(action);
        },events,1,""));
    }
    /** 每轮仅执行一个完整动作，记录脱敏结果并检查剩余调用次数。 */
    Mono<Void> round(Session session,ToolSession workspace,Function<ModelCall,Mono<Void>> events,int step,String result){
        if(step>Worker.MAX_STEPS)return Mono.error(new Failure("STEP_LIMIT"));
        return events.apply(ModelCall.started(step)).then(Mono.defer(()->{
            long start=System.nanoTime();
            return Mono.defer(()->session.next(result)).timeout(Duration.ofSeconds(60))
                .switchIfEmpty(Mono.error(new Failure("AGENT_FAILED")))
                .flatMap(action->Mono.fromCallable(()->invoke(workspace,action)).subscribeOn(Repositories.IO))
                .onErrorResume(error->Mono.just(new Turn(null,null,reason(error))))
                .flatMap(turn->{
                    String outcome=turn.failure()!=null?turn.failure():"NO_MATCH".equals(turn.reply())?"NO_MATCH":"OK";
                    var call=ModelCall.completed(step,outcome,turn.action(),start);
                    return events.apply(call).then(Mono.defer(()->{
                        if(turn.failure()!=null)return Mono.error(new Failure(turn.failure()));
                        if("finish".equals(turn.action().name()))return Mono.empty();
                        return round(session,workspace,events,step+1,turn.reply());
                    }));
                });
        }));
    }
    private record Turn(Action action,String reply,String failure){}

    /** 在工作线程内转换错误，避免超时关闭管道后迟到的异常被 Reactor 直接写入日志。 */
    private static Turn invoke(ToolSession workspace,Action action){
        try{return new Turn(action,workspace.act(action),null);}
        catch(Exception error){return new Turn(action,null,reason(error));}
    }

    /** 仅向持久化事件传递平台定义的错误码，避免泄露工具参数。 */
    private static String reason(Throwable error){
        if(error instanceof TimeoutException)return "TIMEOUT";
        return error instanceof Failure?error.getMessage():"AGENT_FAILED";
    }
}

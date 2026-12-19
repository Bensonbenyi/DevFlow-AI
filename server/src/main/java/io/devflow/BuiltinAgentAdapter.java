/** 执行单文件工具循环并限制调用预算和读写范围。 */
package io.devflow;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import tools.jackson.databind.JsonNode;

interface AgentAdapter {
    /** 在指定工作文件上执行任务并等待事件落库。 */
    Mono<Void> run(Job j,Workspace workspace,Function<ModelCall,Mono<Void>> events);
}

@Component
class BuiltinAgentAdapter implements AgentAdapter {
    final ModelClient model;
    /** 注入每次执行使用的模型客户端。 */
    BuiltinAgentAdapter(ModelClient model){this.model=model;}
    /** 为本次执行创建独立会话。 */
    public Mono<Void> run(Job j,Workspace workspace,Function<ModelCall,Mono<Void>> events){
        return Mono.defer(()->round(model.open(j.input()),workspace,events,1,false,""));
    }
    /** 每轮仅执行一个完整动作，记录脱敏结果并检查剩余调用次数。 */
    Mono<Void> round(Session session,Workspace workspace,Function<ModelCall,Mono<Void>> events,int step,boolean read,String result){
        if(step>8)return Mono.error(new Failure("STEP_LIMIT"));
        return events.apply(ModelCall.started(step)).then(Mono.defer(()->{
            long start=System.nanoTime();
            return Mono.defer(()->session.next(result)).timeout(Duration.ofSeconds(60))
                .switchIfEmpty(Mono.error(new Failure("AGENT_FAILED")))
                .flatMap(action->Mono.fromCallable(()->workspace.access(()->execute(workspace.file,action,read)))
                    .subscribeOn(Repositories.IO)
                    .map(reply->new Turn(action,reply,null))
                    .onErrorResume(error->Mono.just(new Turn(action,null,reason(error)))))
                .onErrorResume(error->Mono.just(new Turn(null,null,reason(error))))
                .flatMap(turn->{
                    String outcome=turn.failure()!=null?turn.failure():"NO_MATCH".equals(turn.reply())?"NO_MATCH":"OK";
                    var call=ModelCall.completed(step,outcome,turn.action(),start);
                    return events.apply(call).then(Mono.defer(()->{
                        if(turn.failure()!=null)return Mono.error(new Failure(turn.failure()));
                        if("finish".equals(turn.action().name()))return Mono.empty();
                        return round(session,workspace,events,step+1,true,turn.reply());
                    }));
                });
        }));
    }
    private record Turn(Action action,String reply,String failure){}

    /** 仅向持久化事件传递平台定义的错误码，避免泄露工具参数。 */
    private static String reason(Throwable error){
        if(error instanceof TimeoutException)return "TIMEOUT";
        return error instanceof Failure?error.getMessage():"AGENT_FAILED";
    }
    /** 精确校验工具字段集合与字符串类型。 */
    static void fields(JsonNode a,String... names){
        Failure.require(a!=null&&a.isObject()&&a.size()==names.length,"TOOL_DENIED");
        for(String n:names) Failure.require(a.path(n).isString(),"TOOL_DENIED");
    }
    /** 执行授权工具，写入前要求已读取且旧文本只出现一次。 */
    static String execute(Path file,Action action,boolean read)throws Exception{
        JsonNode a=action.args();
        Failure.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),"TOOL_DENIED");
        return switch(action.name()){
            case "read_file" -> {fields(a);yield Files.readString(file);}
            case "replace_text" -> {
                fields(a,"old","new");
                String old=a.get("old").asString(),value=a.get("new").asString();
                Failure.require(read&&!old.isEmpty(),"TOOL_DENIED");
                String text=Files.readString(file);
                int index=text.indexOf(old);
                if(index<0||index!=text.lastIndexOf(old))yield "NO_MATCH";
                String edited=text.replace(old,value);
                Failure.require(edited.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=32768,"DIFF_BLOCKED");
                Command.safe(edited);
                Files.writeString(file,edited,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS);
                yield "OK";
            }
            case "finish" -> {fields(a,"summary");Failure.require(read,"TOOL_DENIED");yield "DONE";}
            default -> throw new Failure("TOOL_DENIED");
        };
    }
}

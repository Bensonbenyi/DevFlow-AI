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
    Mono<Void> run(Job j,Path file,Function<String,Mono<Void>> events);
}

@Component
class BuiltinAgentAdapter implements AgentAdapter {
    final ModelClient model;
    /** 注入每次执行使用的模型客户端。 */
    BuiltinAgentAdapter(ModelClient model){this.model=model;}
    /** 为本次执行创建独立会话。 */
    public Mono<Void> run(Job j,Path file,Function<String,Mono<Void>> events){
        return Mono.defer(()->round(model.open(j.input()),file,events,1,false,""));
    }
    /** 每轮仅执行一个完整动作，记录脱敏结果并检查剩余调用次数。 */
    Mono<Void> round(Session session,Path file,Function<String,Mono<Void>> events,int step,boolean read,String result){
        if(step>8)return Mono.error(new Failure("STEP_LIMIT"));
        long start=System.nanoTime();
        return session.next(result).timeout(Duration.ofSeconds(60)).switchIfEmpty(Mono.error(new Failure("AGENT_FAILED")))
            .flatMap(action->Mono.fromCallable(()->execute(file,action,read)).subscribeOn(Repositories.IO)
                .flatMap(reply->{
                    // 缺少返回标识时不得把配置值冒充服务端实测值。
                    String model=action.model()!=null && action.model().matches("(?i)glm-[a-z0-9._-]{1,64}")?action.model():"unreported";
                    String log="#"+step+" "+model+" thinking=enabled "+action.name()+" "+file.getFileName()+" "+
                        (reply.equals("NO_MATCH")?"NO_MATCH":"OK")+" "+(System.nanoTime()-start)/1000000+"ms tokens="+action.tokens();
                    return events.apply(log).then(Mono.defer(()->action.name().equals("finish")?Mono.empty():
                        round(session,file,events,step+1,true,reply)));
                })).onErrorMap(TimeoutException.class,e->new Failure("TIMEOUT"));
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

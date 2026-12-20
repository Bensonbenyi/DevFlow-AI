/** 启动本机工作台并定义请求校验、任务和事件数据结构。 */
package io.devflow;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.transaction.ReactiveTransactionManager;
import org.springframework.transaction.reactive.TransactionalOperator;
import org.springframework.web.server.WebFilter;
import org.springframework.http.HttpMethod;
import java.util.*;
import java.util.regex.Pattern;

@SpringBootApplication(exclude=org.springframework.boot.security.autoconfigure.ReactiveUserDetailsServiceAutoConfiguration.class)
@EnableScheduling
public class App {
    /** 启动 Netty 应用与后台任务调度器。 */
    public static void main(String[] args) { SpringApplication.run(App.class,args); }

    /** 统一提供可替换的清理时钟，测试无需修改系统时间。 */
    @Bean java.time.Clock retentionClock(){return java.time.Clock.systemUTC();}

    /** 让任务与事件共享同一个响应式事务。 */
    @Bean TransactionalOperator tx(ReactiveTransactionManager manager) {
        return TransactionalOperator.create(manager);
    }

    /** 在安全链之前核对真实 TLS、固定站点和所有写请求的来源。 */
    @Bean @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE)
    WebFilter localOnly(org.springframework.core.env.Environment env) {
        boolean shared=env.matchesProfiles("p01");
        String origin=env.getProperty("devflow.origin","");
        if(shared && (!origin.matches("https://[a-zA-Z0-9.-]+(:[0-9]+)?") ||
                !env.getProperty("server.ssl.enabled",Boolean.class,false)))
            throw new IllegalStateException("P01 需要 HTTPS 和固定站点地址");
        if(!shared && !Set.of("127.0.0.1","localhost").contains(env.getProperty("server.address","")))
            throw new IllegalStateException("本机模式仅允许回环监听");
        return (exchange, chain) -> {
            var req = exchange.getRequest();
            var host = req.getHeaders().getFirst("Host");
            boolean trusted=host!=null && (shared ?
                req.getSslInfo()!=null && origin.equals("https://"+host) :
                host.matches("(localhost|127[.]0[.]0[.]1)(:[0-9]+)?"));
            boolean write=!Set.of(HttpMethod.GET,HttpMethod.HEAD,HttpMethod.OPTIONS).contains(req.getMethod());
            if (!trusted || (write && !(shared?origin:"http://"+host).equals(req.getHeaders().getOrigin()))) {
                var response=exchange.getResponse();
                response.setRawStatusCode(403);
                response.getHeaders().setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
                return response.writeWith(reactor.core.publisher.Mono.just(response.bufferFactory()
                    .wrap("{\"code\":\"FORBIDDEN\",\"message\":\"Trusted origin required\"}".getBytes())));
            }
            return chain.filter(exchange);
        };
    }
}

class Failure extends RuntimeException {
    final int status;
    /** 指定可返回给客户端的状态码和错误标识。 */
    Failure(int status,String code){ super(code); this.status=status; }
    /** 将普通输入错误映射到 HTTP 400。 */
    Failure(String code){ this(400,code); }
    /** 条件不满足时中止当前操作。 */
    static void require(boolean ok,String code){if(!ok) throw new Failure(code);}
}

record Command(String requestId,String repoId,String branch,String file,String description,
               String acceptanceCriteria,String agent,String title,String scope,String sourceTaskId) {
    /** 普通提交没有重做来源。 */
    Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent,String title,String scope){
        this(requestId,repoId,branch,file,description,criteria,agent,title,scope,null);
    }
    /** 保留旧调用方的单文件语义。 */
    Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent,String title){
        this(requestId,repoId,branch,file,description,criteria,agent,title,"file");
    }
    /** 只有显式指定目录才允许扩大访问范围。 */
    boolean directory(){return "directory".equals(scope);}

    /** 共用同一份跨平台文件名规则，拒绝隐藏目录和设备名。 */
    static void path(String file){
        Failure.require(file!=null && file.length()<=220 &&
            file.matches("[\\p{L}0-9_][\\p{L}0-9_. /-]*") &&
            !file.matches("(?i).*(\\.(pem|key|pfx|p12|env)|id_rsa|id_ed25519|credentials|secrets?)$"),"INVALID_PATH");
        for(String part:file.split("/",-1))
            Failure.require(!part.isBlank() && !part.startsWith(".") && !part.endsWith(".") && !part.endsWith(" ")
                && !part.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])([.].*)?"),"INVALID_PATH");
        safe(file);
    }
    /** 兼容未指定标题的单文件请求。 */
    Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent){
        this(requestId,repoId,branch,file,description,criteria,agent,null);
    }
    static final Pattern SECRET=Pattern.compile("(?i)-----BEGIN [^-]*PRIVATE KEY|(?:password|passwd|secret|token|api[_-]?key)[\"']?\\s*[:=]\\s*[^\\s]{4,}|(?:sk-|gh[pousr]_|github_pat_|AKIA)[a-zA-Z0-9_-]{12,}|[a-f0-9]{32}\\.[a-zA-Z0-9]{12,}|https?://[^/\\s]+@");
    /** 拒绝二进制标志和可识别的凭据片段。 */
    static void safe(String s){
        Failure.require(!SECRET.matcher(s).find() && s.indexOf(0)<0,"SENSITIVE_CONTENT");
    }
    /** 校验字段和跨平台相对路径，规范化重试时比较的输入。 */
    Command validate(){
        Failure.require(agent==null || agent.equals("builtin"),"UNKNOWN_AGENT");
        Failure.require(requestId!=null && requestId.matches("[a-zA-Z0-9_-]{1,80}") &&
            description!=null && !description.isBlank() && description.length()<=4000 &&
            acceptanceCriteria!=null && !acceptanceCriteria.isBlank() && acceptanceCriteria.length()<=1000,"INVALID_INPUT");
        if(directory())Failure.require(file==null,"INVALID_SCOPE");
        else{
            Failure.require(scope==null||scope.equals("file"),"INVALID_SCOPE");
            path(file);
        }
        Failure.require(sourceTaskId==null||sourceTaskId.matches("[1-9][0-9]{0,17}"),"INVALID_SOURCE");
        safe(requestId); safe(description); safe(acceptanceCriteria);
        String body=description.strip();
        String name=title==null?body.substring(0,body.offsetByCodePoints(0,Math.min(80,body.codePointCount(0,body.length())))):title.strip();
        Failure.require(!name.isBlank() && name.codePointCount(0,name.length())<=80,"INVALID_TITLE");
        safe(name);
        return new Command(requestId,repoId,branch,file,body,acceptanceCriteria.strip(),"builtin",name,directory()?"directory":"file",sourceTaskId);
    }
}
record Job(long id,int attempt,Command input,String source,String sha,String status,String phase,
           long version,long seq,java.time.Instant createdAt,java.time.Instant startedAt,String reason,String reviewer,String comment,
           String creator,java.time.Instant reviewedAt,java.time.Instant expiredAt) {
    /** 兼容旧任务快照和测试中的简化构造。 */
    Job(long id,int attempt,Command input,String source,String sha,String status,String phase,long version,long seq,
        java.time.Instant createdAt,java.time.Instant startedAt,String reason,String reviewer,String comment){
        this(id,attempt,input,source,sha,status,phase,version,seq,createdAt,startedAt,reason,reviewer,comment,"local",null,null);
    }
    /** STOPPING 尚未清理完工作区，只有明确完成结算才能结束事件流或等待。 */
    boolean settled(){
        return switch(status){
            case "PENDING_REVIEW","ACCEPTED","REJECTED","FAILED","CANCELED" -> true;
            default -> false;
        };
    }
}
record Event(String taskId,long seq,int attempt,int v,String type,String message,java.time.Instant at,ModelCall call) {}

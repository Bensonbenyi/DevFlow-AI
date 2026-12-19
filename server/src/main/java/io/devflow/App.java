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

@SpringBootApplication
@EnableScheduling
public class App {
    /** 启动 Netty 应用与后台任务调度器。 */
    public static void main(String[] args) { SpringApplication.run(App.class,args); }

    /** 让任务与事件共享同一个响应式事务。 */
    @Bean TransactionalOperator tx(ReactiveTransactionManager manager) {
        return TransactionalOperator.create(manager);
    }

    /** 限制回环主机名，并拒绝缺失或异源的写请求。 */
    @Bean WebFilter localOnly() {
        return (exchange, chain) -> {
            var req = exchange.getRequest();
            var host = req.getHeaders().getFirst("Host");
            if (host == null || !host.matches("(localhost|127[.]0[.]0[.]1)(:[0-9]+)?") ||
                (req.getMethod()==HttpMethod.POST && !("http://"+host).equals(req.getHeaders().getOrigin()))) {
                var response=exchange.getResponse();
                response.setRawStatusCode(403);
                response.getHeaders().setContentType(org.springframework.http.MediaType.APPLICATION_JSON);
                return response.writeWith(reactor.core.publisher.Mono.just(response.bufferFactory()
                    .wrap("{\"code\":\"FORBIDDEN\",\"message\":\"Local origin required\"}".getBytes())));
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
               String acceptanceCriteria,String agent) {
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
        Failure.require(file!=null && file.length()<=220 &&
            file.matches("[\\p{L}0-9_][\\p{L}0-9_. /-]*") &&
            !file.matches("(?i).*(\\.(pem|key|pfx|p12|env)|id_rsa|id_ed25519|credentials|secrets?)$"),"INVALID_PATH");
        for(String part:file.split("/",-1))
            Failure.require(!part.isBlank() && !part.startsWith(".") && !part.endsWith(".") && !part.endsWith(" ")
                && !part.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])([.].*)?"),"INVALID_PATH");
        safe(description); safe(acceptanceCriteria);
        return new Command(requestId,repoId,branch,file,description.strip(),acceptanceCriteria.strip(),"builtin");
    }
}
record Job(long id,int attempt,Command input,String source,String sha,String status,String phase,
           long version,long seq,java.time.Instant createdAt,String reason,String reviewer,String comment) {
    /** STOPPING 尚未清理完工作区，只有明确完成结算才能结束事件流或等待。 */
    boolean settled(){
        return switch(status){
            case "PENDING_REVIEW","ACCEPTED","REJECTED","FAILED" -> true;
            default -> false;
        };
    }
}
record Event(String taskId,long seq,int attempt,int v,String type,String message,java.time.Instant at,ModelCall call) {}

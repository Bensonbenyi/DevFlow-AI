/** 装配工作台服务和同源过滤器。 */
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

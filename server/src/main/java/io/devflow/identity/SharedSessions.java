/** 显式启用 Spring Session，独立命名空间只保存短期登录与 CSRF 状态。 */
package io.devflow.identity;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.session.data.redis.config.annotation.web.server.EnableRedisWebSession;

@Configuration(proxyBeanMethods=false)
@ConditionalOnProperty(name="devflow.shared-session",havingValue="true")
@EnableRedisWebSession(redisNamespace="devflow:session",maxInactiveIntervalInSeconds=1800)
class SharedSessions {
    /** Redis 断线时拒绝访问，避免将连接详情输出为框架错误日志。 */
    @org.springframework.context.annotation.Bean
    @org.springframework.core.annotation.Order(org.springframework.core.Ordered.HIGHEST_PRECEDENCE+1)
    org.springframework.web.server.WebFilter sessionUnavailable(){
        return (exchange,chain)->chain.filter(exchange).onErrorResume(error->{
            for(Throwable cause=error;cause!=null;cause=cause.getCause()){
                if(cause instanceof io.lettuce.core.RedisException ||
                    cause instanceof org.springframework.data.redis.RedisConnectionFailureException){
                    if(exchange.getResponse().setRawStatusCode(503))return exchange.getResponse().setComplete();
                }
            }
            return reactor.core.publisher.Mono.error(error);
        });
    }
}

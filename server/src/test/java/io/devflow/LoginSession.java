/** 集成测试通过真实登录和 CSRF 交换创建独立客户端，不绕过安全过滤链。 */
package io.devflow;
import io.devflow.domain.Actor;
import io.devflow.identity.AccessPolicy;

import java.time.Duration;
import org.springframework.test.web.reactive.server.WebTestClient;

record LoginSession(String origin,String cookie,String token,String id){
    /** 管理口令由本机部署脚本提供。 */
    static LoginSession admin(String origin){return login(origin,"admin",System.getenv("DEVFLOW_ADMIN_PASSWORD"));}

    /** 登录前后分别获取令牌，捕获轮换后的会话号。 */
    static LoginSession login(String origin,String name,String password){
        var web=WebTestClient.bindToServer().baseUrl(origin).defaultHeader("Origin",origin).build();
        var csrf=web.get().uri("/api/v1/csrf").exchange().expectStatus().isOk().expectBody(Grant.class).returnResult();
        var login=web.post().uri("/api/v1/login").cookie("SESSION",csrf.getResponseCookies().getFirst("SESSION").getValue())
            .header("X-CSRF-TOKEN",csrf.getResponseBody().token()).bodyValue(new AccessPolicy.Credentials(name,password))
            .exchange().expectStatus().isOk().expectBody(Actor.class).returnResult();
        String cookie=login.getResponseCookies().getFirst("SESSION").getValue();
        var grant=web.get().uri("/api/v1/csrf").cookie("SESSION",cookie).exchange().expectStatus().isOk()
            .expectBody(Grant.class).returnResult();
        if(grant.getResponseCookies().containsKey("SESSION"))cookie=grant.getResponseCookies().getFirst("SESSION").getValue();
        String token=grant.getResponseBody().token();
        return new LoginSession(origin,cookie,token,login.getResponseBody().id());
    }
    record Grant(String token){}
    /** 保持与浏览器相同的同源、Cookie 和请求头。 */
    WebTestClient client(){
        return WebTestClient.bindToServer().baseUrl(origin).defaultHeader("Origin",origin)
            .defaultCookie("SESSION",cookie).defaultHeader("X-CSRF-TOKEN",token)
            .responseTimeout(Duration.ofSeconds(45)).build();
    }
}

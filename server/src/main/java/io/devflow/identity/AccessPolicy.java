/** 会话只保存账号快照。每次请求和持续订阅均核对数据库中的启用状态与会话版本。 */
package io.devflow.identity;
import io.devflow.domain.Actor;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.task.Store;

import java.util.*;
import java.time.Duration;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.*;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.ServerSecurityContextRepository;
import org.springframework.security.web.server.csrf.CsrfToken;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.*;
import reactor.core.publisher.*;
import reactor.core.scheduler.Schedulers;

@RestController
@RequestMapping("/api/v1")
public class AccessPolicy implements ServerSecurityContextRepository {
    public final Store store;
    public final BCryptPasswordEncoder encoder=new BCryptPasswordEncoder();
    public static final String KEY="devflow.actor";

    /** 账号与任务使用同一响应式数据库。 */
    public AccessPolicy(Store store){this.store=store;}

    /** 首次启动在接受登录前创建管理员，后续启动不会重置密码。 */
    @Bean ApplicationRunner bootstrap(@Value("${DEVFLOW_ADMIN_PASSWORD:}") String password){
        return args->store.db.sql("select id from users where admin").map(r->r.get(0,String.class)).first()
            .switchIfEmpty(Mono.defer(()->register(new Credentials("admin",password),true).map(Actor::id))).block();
    }

    /** 保留 Spring 默认会话 CSRF 保护，禁用其他登录渠道和默认跳转。 */
    @Bean SecurityWebFilterChain security(ServerHttpSecurity http){
        return http.securityContextRepository(this)
            .httpBasic(c->c.disable()).formLogin(c->c.disable()).logout(c->c.disable())
            .requestCache(c->c.disable())
            .exceptionHandling(c->c.accessDeniedHandler((exchange,error)->{
                exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
                return store.audit("DENIED",null,null,null).then(exchange.getResponse().setComplete());
            }).authenticationEntryPoint((exchange,error)->{
                exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
                return exchange.getResponse().setComplete();
            }))
            .authorizeExchange(c->c.pathMatchers("/api/v1/csrf","/api/v1/login").permitAll()
                .pathMatchers("/actuator","/actuator/**").access((auth,ctx)->{
                    // 同时要求 TCP 对端为本机与管理员身份，不读取转发头。
                    var peer=ctx.getExchange().getRequest().getRemoteAddress();
                    boolean local=peer!=null && peer.getAddress()!=null && peer.getAddress().isLoopbackAddress();
                    return auth.map(a->local && a.getPrincipal() instanceof Actor actor && actor.admin())
                        .defaultIfEmpty(false).map(org.springframework.security.authorization.AuthorizationDecision::new);
                })
                .pathMatchers("/api/v1/admin/**").hasRole("ADMIN")
                .pathMatchers("/api/**").authenticated().anyExchange().permitAll()).build();
    }

    /** 读取经过过滤链认证的主体，禁止降级到旧身份。 */
    public static Mono<Actor> current(){
        return ReactiveSecurityContextHolder.getContext().map(c->(Actor)c.getAuthentication().getPrincipal())
            .switchIfEmpty(Mono.error(new Failure(401,"LOGIN_REQUIRED")));
    }

    /** 管理员保留全局管理权，成员每次从数据库核验仓库权限。 */
    public static Mono<Boolean> permitted(Store store,Actor actor,String repo){
        if(actor.admin())return Mono.just(true);
        return store.db.sql("select exists(select 1 from repository_grants where user_id=:id and repo_id=:repo)")
            .bind("id",actor.id()).bind("repo",repo).map(r->r.get(0,Boolean.class)).one();
    }

    /** 在重放和抓取之前拒绝无权请求。 */
    public static Mono<Actor> requireRepo(Store store,Actor actor,String repo){
        return permitted(store,actor,repo).flatMap(ok->ok?Mono.just(actor):
            store.audit("DENIED",null,null,null).then(Mono.error(new Failure(403,"FORBIDDEN"))));
    }

    /** 同时校验任务归属与当前仓库权限。 */
    public static Mono<Job> authorized(Store store,long id){
        return current().flatMap(a->store.get(id).flatMap(j->a.owns(j)?requireRepo(store,a,j.input().repoId()).thenReturn(j):
            store.audit(a.username(),"DENIED",id,null,null,"FORBIDDEN").then(Mono.error(new Failure(403,"FORBIDDEN")))));
    }

    /** 登录成功时换会话号，清除登录前的 CSRF 令牌。 */
    public Mono<Void> save(ServerWebExchange exchange,SecurityContext context){
        return exchange.getSession().flatMap(session->{
            session.getAttributes().clear();
            session.getAttributes().put(KEY,context.getAuthentication().getPrincipal());
            return session.changeSessionId();
        });
    }

    /** 根据当前角色生成框架识别的授权信息。 */
    public SecurityContext context(Actor actor){
        return new SecurityContextImpl(UsernamePasswordAuthenticationToken.authenticated(actor,null,
            List.of(new SimpleGrantedAuthority(actor.admin()?"ROLE_ADMIN":"ROLE_MEMBER"))));
    }

    /** 停用再启用也不恢复旧会话。 */
    public static Mono<Boolean> valid(Store store,Actor actor){
        return store.db.sql("select exists(select 1 from users where id=:id and enabled and epoch=:epoch)")
            .bind("id",actor.id()).bind("epoch",actor.epoch()).map(r->r.get(0,Boolean.class)).one();
    }

    /** 过期会话按未登录处理。 */
    public Mono<SecurityContext> load(ServerWebExchange exchange){
        return exchange.getSession().flatMap(s->Mono.justOrEmpty(s.<Actor>getAttribute(KEY)))
            .filterWhen(actor->valid(store,actor)).map(this::context);
    }

    /** 长连接独立检查退出和停用，避免空闲流持有旧权限。 */
    public static Mono<Long> revoked(Store store,WebSession session,Actor actor,String repo){
        return Flux.interval(Duration.ofMillis(300)).onBackpressureDrop()
            .concatMap(n->session.isExpired()||!actor.equals(session.getAttribute(KEY))?
                Mono.just(n):valid(store,actor).flatMap(ok->ok?permitted(store,actor,repo):Mono.just(false)).filter(ok->!ok).map(ignored->n),1).next();
    }

    /** 将 Spring 生成的请求令牌交给同源页面。 */
    @GetMapping("/csrf")
    public Mono<Map<String,String>> csrf(ServerWebExchange exchange){
        return exchange.<Mono<CsrfToken>>getRequiredAttribute(CsrfToken.class.getName())
            .map(token->Map.of("token",token.getToken()));
    }

    public record Credentials(String username,String password){}
    public record Member(String id,String username,boolean admin,boolean enabled){}
    public record Toggle(Boolean enabled){}

    /** 仅在工作线程进行有成本的密码比较。 */
    @PostMapping("/login")
    public Mono<Actor> login(@RequestBody Credentials c,ServerWebExchange exchange){
        if(c.username()==null||c.password()==null||c.password().length()>72)
            return Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED));
        return store.db.sql("select * from users where username=:name and enabled").bind("name",c.username())
            .map(r->Map.entry(new Actor(r.get("id",String.class),c.username(),r.get("admin",Boolean.class),
                r.get("epoch",Long.class)),r.get("password_hash",String.class))).one()
            .publishOn(Schedulers.boundedElastic()).filter(row->encoder.matches(c.password(),row.getValue()))
            .map(Map.Entry::getKey).switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.UNAUTHORIZED)))
            .flatMap(a->save(exchange,context(a)).thenReturn(a));
    }

    /** 销毁当前登录会话。 */
    @PostMapping("/logout")
    public Mono<Map<String,Boolean>> logout(WebSession session){return session.invalidate().thenReturn(Map.of("ok",true));}

    /** 返回本人身份。 */
    @GetMapping("/me")
    public Mono<Actor> me(){return current();}

    /** 账号名只用于展示和登录，任务始终关联独立生成的 ID。 */
    public Mono<Actor> register(Credentials c,boolean admin){
        if(c.username()==null||!c.username().matches("[a-zA-Z0-9_-]{2,32}")||c.password()==null||
            c.password().isBlank()||c.password().length()<12||c.password().getBytes(java.nio.charset.StandardCharsets.UTF_8).length>72)
            return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST));
        var actor=new Actor(UUID.randomUUID().toString(),c.username(),admin,0);
        return Mono.fromCallable(()->encoder.encode(c.password())).subscribeOn(Schedulers.boundedElastic())
            .flatMap(hash->store.db.sql("insert into users(id,username,password_hash,admin) values(:id,:name,:hash,:admin)")
                .bind("id",actor.id()).bind("name",actor.username()).bind("hash",hash).bind("admin",admin).then())
            .thenReturn(actor).onErrorMap(org.springframework.dao.DuplicateKeyException.class,
                e->new ResponseStatusException(HttpStatus.CONFLICT));
    }

}

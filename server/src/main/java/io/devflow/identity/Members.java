/** 管理成员和会话版本。 */
package io.devflow.identity;
import io.devflow.domain.Actor;
import io.devflow.task.Store;

import java.util.*;
import org.springframework.context.annotation.*;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.context.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.*;
import reactor.core.publisher.*;

@RestController
@RequestMapping("/api/v1")
public class Members {
    public final Store store;
    public final AccessPolicy sessions;
    /** 注入共享事务所用的数据访问服务。 */
    public Members(Store store,AccessPolicy sessions){this.store=store;this.sessions=sessions;}
    /** 管理员只能新增普通成员。 */
    @PostMapping("/admin/users")
    public Mono<Actor> add(@RequestBody AccessPolicy.Credentials c){return sessions.register(c,false)
        .flatMap(a->store.audit("ADD_USER",null,null,a.username()).thenReturn(a)).as(store.tx::transactional);}

    /** 管理页不读取密码摘要。 */
    @GetMapping("/admin/users")
    public Flux<AccessPolicy.Member> users(){
        return store.db.sql("select id,username,admin,enabled from users order by username")
            .map(r->new AccessPolicy.Member(r.get(0,String.class),r.get(1,String.class),r.get(2,Boolean.class),r.get(3,Boolean.class))).all();
    }

    /** 状态和版本同一条语句更新，禁止停用管理员。 */
    @PatchMapping("/admin/users/{id}")
    public Mono<Map<String,Boolean>> toggle(@PathVariable String id,@RequestBody AccessPolicy.Toggle change){
        if(change.enabled()==null)return Mono.error(new ResponseStatusException(HttpStatus.BAD_REQUEST));
        return store.db.sql("update users set enabled=:on,epoch=epoch+1 where id=:id and not admin returning username")
            .bind("on",change.enabled()).bind("id",id).map(r->r.get(0,String.class)).one()
            .flatMap(name->store.audit(change.enabled()?"ENABLE":"DISABLE",null,null,name)
                .thenReturn(Map.of("enabled",change.enabled()))).as(store.tx::transactional)
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)));
    }
}

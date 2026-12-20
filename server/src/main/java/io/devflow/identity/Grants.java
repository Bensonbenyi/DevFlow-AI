/** 管理仓库授权。 */
package io.devflow.identity;
import io.devflow.git.Repositories;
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
public class Grants {
    public final Store store;
    public final Repositories repos;
    /** 注入共享事务所用的数据访问服务。 */
    public Grants(Store store,Repositories repos){this.store=store;this.repos=repos;}
    /** 仅向管理员列出授权关系，避免返回仓库路径。 */
    @GetMapping("/admin/grants")
    public Flux<Map<String,String>> grants(){
        return store.db.sql("select user_id,repo_id from repository_grants")
            .map(r->Map.of("user",r.get(0,String.class),"repo",r.get(1,String.class))).all();
    }

    /** 按白名单幂等增删授权，和审计记录一起提交。 */
    @RequestMapping(value="/admin/repositories/{repo}/members/{id}",method={RequestMethod.PUT,RequestMethod.DELETE})
    public Mono<Map<String,Boolean>> grant(@PathVariable String repo,@PathVariable String id,ServerWebExchange exchange){
        boolean add=exchange.getRequest().getMethod()==org.springframework.http.HttpMethod.PUT;
        if(repos.sources.keySet().stream().noneMatch(r->r.repoId().equals(repo)))
            return Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND));
        String sql=add?"insert into repository_grants values(:id,:repo) on conflict do nothing":
            "delete from repository_grants where user_id=:id and repo_id=:repo";
        return store.db.sql("select username from users where id=:id and not admin for update")
            .bind("id",id).map(r->r.get(0,String.class)).one()
            .switchIfEmpty(Mono.error(new ResponseStatusException(HttpStatus.NOT_FOUND)))
            .flatMap(name->store.db.sql(sql).bind("id",id).bind("repo",repo).then()
                .then(store.audit((add?"GRANT:":"REVOKE:")+repo,null,null,name)))
            .thenReturn(Map.of("granted",add)).as(store.tx::transactional);
    }
}

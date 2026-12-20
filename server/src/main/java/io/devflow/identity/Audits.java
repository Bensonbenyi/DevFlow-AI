/** 分页查询审计记录。 */
package io.devflow.identity;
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
public class Audits {
    public final Store store;
    /** 注入共享事务所用的数据访问服务。 */
    public Audits(Store store){this.store=store;}
    public record Audit(java.time.Instant at,String actor,String action,String result,String taskId,String sourceId,
                 String targetUser,String reason){}

    /** 同时检索来源与新任务，按时间倒序分页，不返回正文或日志。 */
    @GetMapping("/admin/audits")
    public Flux<Audit> audits(@RequestParam(required=false) Long taskId,@RequestParam(defaultValue="") String actor,
            @RequestParam(required=false) java.time.Instant from,@RequestParam(required=false) java.time.Instant to,
            @RequestParam(defaultValue="1") int page){
        if(page<1)throw new ResponseStatusException(HttpStatus.BAD_REQUEST);
        return store.db.sql("""
            select * from audit_logs where (:task=0 or task_id=:task or source_id=:task)
            and (:actor='' or actor=:actor) and at>=:start and at<=:end
            order by at desc,id desc limit 50 offset :skip
            """).bind("task",taskId==null?0L:taskId).bind("actor",actor)
            .bind("start",from==null?java.time.Instant.EPOCH:from)
            .bind("end",to==null?java.time.Instant.parse("9999-12-31T23:59:59Z"):to)
            .bind("skip",(page-1L)*50)
            .map(r->new Audit(Store.time(r,"at"),r.get("actor",String.class),r.get("action",String.class),
                r.get("result",String.class),Objects.toString(r.get("task_id"),null),Objects.toString(r.get("source_id"),null),
                r.get("target_user",String.class),r.get("reason",String.class))).all();
    }
}

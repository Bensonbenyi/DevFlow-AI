/** 读取补丁和处理一次性验收。 */
package io.devflow.http;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.identity.AccessPolicy;
import io.devflow.task.Store;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.*;

@RestController
@RequestMapping("/api/v1")
public class ReviewApi {
    public final Store store;
    /** 注入共享事务所用的数据访问服务。 */
    public ReviewApi(Store store){this.store=store;}
    /** 先校验当前归属和仓库权限，防止用过期状态探测别人的任务。 */
    public Mono<Job> available(long id){
        return AccessPolicy.authorized(store,id).flatMap(j->j.expiredAt()==null?Mono.just(j):
            Mono.error(new Failure(410,"EXPIRED")));
    }
    /** 新客户端同时获取文件统计与补丁，保留原有纯文本下载契约。 */
    @GetMapping(value="/tasks/{id}/diff",params="format=json")
    public Mono<Map<String,Object>> preview(@PathVariable long id){return available(id).flatMap(j->store.preview(id));}

    /** 以文本预览补丁或返回下载附件。 */
    @GetMapping("/tasks/{id}/diff")
    public Mono<ResponseEntity<String>> diff(@PathVariable long id,@RequestParam(defaultValue="false") boolean download){
        return available(id).flatMap(j->store.diff(id))
            .flatMap(patch->download?store.audit("DOWNLOAD",id,null,null).thenReturn(patch):Mono.just(patch)).map(patch->{
            var response=ResponseEntity.ok().contentType(MediaType.parseMediaType("text/plain;charset=UTF-8"));
            if(download) response.header("Content-Disposition","attachment; filename=task-"+id+".patch");
            return response.body(patch);
        });
    }
    public record Review(String decision,String comment){}
    /** 提交一次性验收决定。 */
    @PostMapping("/tasks/{id}/review")
    public Mono<ResponseEntity<?>> review(@PathVariable long id,@RequestBody Review r){
        return AccessPolicy.authorized(store,id).flatMap(j->AccessPolicy.current()
            .flatMap(a->Api.guarded(store,a,j.input().repoId(),store.review(id,r.decision(),r.comment(),a.username()))))
            .<ResponseEntity<?>>map(j->ResponseEntity.ok(new Api.View(j)))
            .onErrorResume(Failure.class,e->e.status==409?AccessPolicy.authorized(store,id).map(j->ResponseEntity.status(409)
                .body(Map.of("code","STATE_CONFLICT","message","该任务已不在待验收状态","task",new Api.View(j)))):Mono.error(e));
    }
}

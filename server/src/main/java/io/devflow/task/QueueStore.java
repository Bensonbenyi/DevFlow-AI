/** 在同一事务内锁定唯一名额并领取队首。 */
package io.devflow.task;
import io.devflow.domain.Job;

import reactor.core.publisher.Mono;

final class QueueStore {
    private final Store store;
    /** 沿用任务事务和事件写入路径。 */
    QueueStore(Store store){this.store=store;}
    /** 入队和领取统一先锁唯一名额，锁只持续到短事务结束。 */
    Mono<Boolean> lockSlot(){
        return store.db.sql("select task_id is null as free from execution_slots where id=1 for update")
            .map(r->r.get("free",Boolean.class)).one();
    }
    /** 严格锁定队首，代次、占位和事件全部提交后才向执行器返回任务。 */
    Mono<Job> claim(long id,int attempt){
        Mono<Job> result=lockSlot().filter(Boolean::booleanValue).flatMap(free->store.db.sql("""
            update tasks set status='RUNNING',phase='PREPARE',attempt=attempt+1,started_at=clock_timestamp()
            where status='QUEUED' and (:task=0 or (id=:task and attempt+1=:next)) and id=(
              select id from tasks where status='QUEUED' order by queued_at,id limit 1 for update)
            returning *
            """).bind("task",id).bind("next",attempt).map(Store::map).one())
            .flatMap(j->store.db.sql("update execution_slots set task_id=:id,attempt=:a where id=1 and task_id is null")
                .bind("id",j.id()).bind("a",j.attempt()).fetch().rowsUpdated().map(Store::one)
                .then(store.event(j,"status","RUNNING")).then(store.get(j.id())));
        // 保持单值事务边界，禁止直接将事务内的 Flux 元素交给执行器。
        return store.tx.transactional(result);
    }

}

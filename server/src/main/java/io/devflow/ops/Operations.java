/** 采集固定维度的调度、连接池与长连接指标，抓取端点不直接执行 SQL。 */
package io.devflow.ops;
import io.devflow.http.EventStream;
import io.devflow.task.Store;
import io.devflow.worker.WorkerRuntime;

import io.micrometer.core.instrument.*;
import io.r2dbc.pool.ConnectionPool;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public class Operations {
    public final Store store;
    public final AtomicInteger queue=new AtomicInteger(-1),busy=new AtomicInteger(-1);
    public final Timer acquire;

    /** 复用应用的池与仪表注册表，任务号只写日志。 */
    public Operations(Store store,WorkerRuntime runtime,EventStream api,MeterRegistry meters){
        this.store=store;
        meters.gauge("devflow.queue.depth",queue);
        meters.gauge("devflow.slot.busy",busy);
        meters.gauge("devflow.sse.active",api.subscribers);
        FunctionCounter.builder("devflow.cleanup.failures",runtime.cleanupFailures,n->n.doubleValue()).register(meters);
        acquire=meters.timer("devflow.pool.acquire");
        if(store.db.getConnectionFactory() instanceof ConnectionPool pool)
            pool.getMetrics().ifPresent(stats->{
                meters.gauge("devflow.pool.pending",stats,s->s.pendingAcquireSize());
                meters.gauge("devflow.pool.acquired",stats,s->s.acquiredSize());
            });
    }

    /** 每五秒采样一次连接获取耗时，数据库不可达时使用 -1 区分未知值和空闲。 */
    @Scheduled(fixedDelay=5000)
    public Mono<Void> sample(){
        return Mono.defer(()->{
            var start=Timer.start();
            return store.db.inConnection(connection->{
                start.stop(acquire);
                return Mono.from(connection.createStatement("""
                    select (select count(*) from tasks where status='QUEUED'),(task_id is not null)::int
                    from execution_slots where id=1
                    """).execute()).flatMap(result->Mono.from(result.map((r,meta)->{
                        queue.set(r.get(0,Long.class).intValue());
                        busy.set(r.get(1,Integer.class));
                        return true;
                    })));
            }).then();
        }).onErrorResume(error->{
            queue.set(-1);
            busy.set(-1);
            return Mono.empty();
        });
    }
}

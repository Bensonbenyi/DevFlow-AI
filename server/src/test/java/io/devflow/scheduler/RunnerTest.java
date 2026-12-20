/** 注入写库异常和丢失的事务回执，验证重试、代次保护与日志脱敏。 */
package io.devflow.scheduler;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.task.Store;
import io.devflow.worker.WorkerRuntime;

import java.time.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.dao.DataAccessResourceFailureException;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

@ExtendWith(OutputCaptureExtension.class)
class RunnerTest {
    final Store store=mock(Store.class);
    final Runner runner=new Runner(store,null,null,null);
    final Job job=snapshot("RUNNING",1);
    final Runner.Result success=new Runner.Result("patch",null);

    /** 只构造结算所需的状态、代次和停止原因。 */
    Job snapshot(String status,int attempt){
        return new Job(7,attempt,null,"LOCAL","sha",status,"CHECK",2,2,Instant.EPOCH,Instant.EPOCH,
            status.equals("STOPPING")?"TIMEOUT":null,null,null);
    }

    /** 模拟带有敏感正文的连接错误，日志只能包含类型。 */
    <T> Mono<T> disconnected(){
        return Mono.error(new DataAccessResourceFailureException("fixtureI03Leak"));
    }

    /** 已经提交或名额已转交新代次时不能再次写入。 */
    @Test void lostReceipt(CapturedOutput output){
        when(store.settle(job,"patch",null)).thenReturn(disconnected());
        when(store.active()).thenReturn(Mono.empty()).thenReturn(Mono.just(snapshot("RUNNING",2)));
        for(int i=0;i<2;i++)runner.finish(job,success,Mono.empty()).block(Duration.ofSeconds(2));
        verify(store,times(2)).settle(any(),any(),any());
        verify(store,times(2)).active();
        assertTrue(output.getAll().contains("task=7 attempt=1"));
        assertFalse(output.getAll().contains("fixtureI03Leak"));
    }

    /** 永久冲突不会启动定时重试或覆盖原任务状态。 */
    @Test void conflict(CapturedOutput output){
        when(store.settle(job,"patch",null)).thenReturn(disconnected());
        when(store.active()).thenReturn(Mono.just(job));
        when(store.settle(job,null,"ARTIFACT_FAILED")).thenReturn(Mono.error(new Failure("STATE_CONFLICT")));
        runner.finish(job,success,Mono.empty()).block(Duration.ofSeconds(1));
        verify(store).active();
        verify(store).settle(job,null,"ARTIFACT_FAILED");
        assertTrue(output.getAll().contains("STATE_CONFLICT"));
    }

    /** 暂时断线期间每次重试均核对占位，恢复后只结算一次，连续重试日志限频。 */
    @Test void recover(CapturedOutput output){
        when(store.settle(job,"patch",null)).thenReturn(disconnected());
        when(store.active()).thenReturn(disconnected()).thenReturn(disconnected()).thenReturn(Mono.just(job));
        when(store.settle(job,null,"ARTIFACT_FAILED")).thenReturn(Mono.empty());
        StepVerifier.withVirtualTime(()->runner.finish(job,success,Mono.empty()))
            .thenAwait(Duration.ofSeconds(4)).verifyComplete();
        verify(store,times(3)).active();
        verify(store).settle(job,null,"ARTIFACT_FAILED");
        assertEquals(1,output.getAll().lines().filter(line->line.contains("stage=SETTLE")).count());
        assertFalse(output.getAll().contains("fixtureI03Leak"));
    }

    /** 停止更新丢失回执时从数据库继续，避免重复发布 STOPPING。 */
    @Test void stopReceipt(){
        var stopped=snapshot("STOPPING",1);
        when(store.stopping(job)).thenReturn(disconnected());
        when(store.active()).thenReturn(Mono.just(stopped));
        when(store.settle(stopped,null,"TIMEOUT")).thenReturn(Mono.empty());
        runner.finish(job,new Runner.Result(null,"TIMEOUT"),Mono.empty()).block(Duration.ofSeconds(2));
        verify(store).stopping(job);
        verify(store).settle(stopped,null,"TIMEOUT");
    }

    /** 即使停止更新永久失败，也要等正在进行的清理结束且不得调用结算。 */
    @Test void stopConflict(){
        when(store.stopping(job)).thenReturn(Mono.error(new Failure("STATE_CONFLICT")));
        when(store.active()).thenReturn(Mono.just(job));
        var cleanup=reactor.core.publisher.Sinks.<Void>one();
        var done=runner.finish(job,new Runner.Result(null,"TIMEOUT"),cleanup.asMono()).toFuture();
        assertFalse(done.isDone());
        cleanup.tryEmitEmpty();
        assertTrue(done.isDone());
        verify(store).stopping(job);
        verify(store,never()).settle(any(),any(),any());
    }

    /** 非法实例名必须在访问 Docker 或执行领取事务之前被拒绝。 */
    @Test void invalidInstance(){
        for(String invalid:new String[]{"","BAD","a".repeat(41),"bad/name"}){
            var error=assertThrows(IllegalArgumentException.class,()->new WorkerRuntime(invalid,"unused"));
            assertTrue(error.getMessage().contains("INVALID_INSTANCE"));
        }
    }
}

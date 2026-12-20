/** 定义调度契约。 */
package io.devflow.scheduler;
import io.devflow.domain.Job;

import reactor.core.publisher.Mono;

public interface ExecutionRunner {
    /** 从固定提交执行一代任务，结算完成后才结束订阅。 */
    Mono<Void> run(Job job);
}

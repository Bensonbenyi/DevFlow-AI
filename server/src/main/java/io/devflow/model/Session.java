/** 单次任务模型会话。 */
package io.devflow.model;
import io.devflow.domain.Action;

import reactor.core.publisher.Mono;

public interface Session {
    /** 提交上一轮结果并返回一个候选动作。 */
    Mono<Action> next(String result);
}

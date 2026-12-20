/** 保留一次续编入口，修正仍使用原任务的调用和时间预算。 */
package io.devflow.agent;

import java.util.function.Function;
import reactor.core.publisher.Mono;

public record AgentResult(Function<String,Mono<Void>> repair) {}

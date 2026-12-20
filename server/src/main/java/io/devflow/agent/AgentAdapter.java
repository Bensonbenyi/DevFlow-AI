/** 定义执行器调用契约。 */
package io.devflow.agent;
import io.devflow.domain.Job;
import io.devflow.domain.ModelCall;
import io.devflow.worker.ToolSession;

import java.util.function.Function;
import reactor.core.publisher.Mono;

public interface AgentAdapter {
    /** 在指定工作文件上执行任务并等待事件落库。 */
    Mono<AgentResult> run(Job j,ToolSession workspace,Function<ModelCall,Mono<Void>> events);
}

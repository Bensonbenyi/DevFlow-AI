/** 定义执行器调用契约。 */
package io.devflow.agent;
import io.devflow.domain.Job;
import io.devflow.domain.ModelCall;
import io.devflow.worker.ToolSession;

import java.util.function.Function;
import reactor.core.publisher.Mono;

public interface AgentAdapter {
    /** 只读入口不提供原任务、历史、源码或文件工具。外部 CLI 使用独立的空容器。 */
    default Mono<io.devflow.domain.Action> review(String criteria,String patch,io.devflow.worker.ContainerSession isolated){
        return Mono.error(new io.devflow.domain.Failure("REVIEW_FAILED"));
    }
    /** 在指定工作文件上执行任务并等待事件落库。 */
    Mono<AgentResult> run(Job j,ToolSession workspace,Function<ModelCall,Mono<Void>> events);
}

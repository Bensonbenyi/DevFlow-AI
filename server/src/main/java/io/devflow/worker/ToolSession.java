/** 受限文件工具契约，生产环境通过容器管道执行。 */
package io.devflow.worker;
import io.devflow.domain.Action;

public interface ToolSession {
    /** 仅供控制面查阅未冻结的改动，不向模型注册此动作。 */
    default String preview()throws Exception{throw new io.devflow.domain.Failure("REVIEW_FAILED");}
    /** 仅执行当前代次的候选动作。 */
    String act(Action action)throws Exception;
}

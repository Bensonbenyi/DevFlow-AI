/** 通过 Spring AI 接入智谱并将完整模型流转换为工具动作。 */
package io.devflow.model;
import io.devflow.domain.Command;

public interface ModelClient {
    /** 为任务创建不共享历史的模型会话。 */
    Session open(Command input);
    /** 报告当前客户端是否能接受任务。 */
    default boolean ready(){return true;}
}

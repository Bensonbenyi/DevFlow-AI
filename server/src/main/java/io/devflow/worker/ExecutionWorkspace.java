/** 本地容器与独立执行节点共用的单代工作区。 */
package io.devflow.worker;

import java.util.Map;
import reactor.core.publisher.Mono;

public interface ExecutionWorkspace extends ToolSession {
    /** 从控制面核验的快照准备一次执行。 */
    void prepare(Map<String,String> files,boolean directory)throws Exception;
    /** 取回当前代次候选补丁。 */
    String collect()throws Exception;
    /** 在前一容器回收后进行验证或一次修正。 */
    String next(Map<String,String> files,String patch,boolean verify)throws Exception;
    /** 必须确认工作区已经停止才允许结算。 */
    Mono<Void> cleanup();
    /** 本地执行直接采用调度进程核验过的镜像。 */
    default String image(String fallback){return fallback;}
    /** 本地工作区无需租约，远端通过此信号报告心跳失败。 */
    default Mono<Void> watch(){return Mono.never();}
}

/** 调度前校验部署配置，固定当前进程使用的本地镜像 ID。 */
package io.devflow.worker;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public final class WorkerRuntime {
    // 清理发生在独立线程，通过当前实例归集计数。
    public final java.util.concurrent.atomic.AtomicLong cleanupFailures=new java.util.concurrent.atomic.AtomicLong();
    public final String instance;
    public final String imageId;

    /** 启动失败时只提示配置项和排查步骤，避免回显环境变量。 */
    public WorkerRuntime(@Value("${devflow.instance:local}") String instance,
                  @Value("${devflow.worker.image}") String image){
        if(!instance.matches("[a-z0-9-]{1,40}"))
            throw new IllegalArgumentException("INVALID_INSTANCE：devflow.instance 仅允许 1～40 位小写字母、数字或连字符");
        this.instance=instance;
        try{
            imageId=ContainerSession.docker("image","inspect","--format","{{.Id}}","--",image);
            if(!imageId.matches("sha256:[0-9a-f]{64}"))throw new IllegalStateException();
        }catch(Exception e){
            if(e instanceof InterruptedException)Thread.currentThread().interrupt();
            throw new IllegalStateException("WORKER_IMAGE_UNAVAILABLE：请检查 Docker 引擎、devflow.worker.image 和 scripts/build-worker.ps1",e);
        }
    }
}

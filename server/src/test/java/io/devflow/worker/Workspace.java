/** 仅供本机契约对照与关闭时序测试，读写、收集和关闭共用同一把锁。 */
package io.devflow.worker;
import io.devflow.domain.Action;
import io.devflow.worker.FileTools;
import io.devflow.worker.ToolSession;

import java.nio.file.Path;
import java.util.concurrent.Callable;

public final class Workspace implements ToolSession {
    public final FileTools tools;
    /** 使用与容器相同的受限工具执行本机契约测试。 */
    public String act(Action action)throws Exception{return access(()->tools.act(action));}

    public final Path dir;
    public final Path file;
    private boolean closed;

    /** 使用已校验的相对路径定位唯一授权文件。 */
    public Workspace(Path dir,String relative){
        this.dir=dir;
        tools=new FileTools(dir);
        this.file=dir.resolve(relative);
    }

    /** 串行访问文件系统，拒绝取消后迟到的操作。 */
    public synchronized <T> T access(Callable<T> operation)throws Exception{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedException();
        return operation.call();
    }

    /** 等待已进入临界区的操作退出，并让后续操作在触盘前失败。 */
    public synchronized void close(){
        closed=true;
    }
}

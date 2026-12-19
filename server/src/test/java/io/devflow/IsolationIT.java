/** 对照本机与容器工具契约，实测运行资源、代次校验和异常回收。 */
package io.devflow;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static io.devflow.ContainerSession.docker;

class IsolationIT {
    /** 相同模型替身在两种工作区执行同一组动作。 */
    void edit(ToolSession session)throws Exception{
        assertEquals("你好 A\n",session.act(new Action("read_file",Worker.JSON.createObjectNode(),null,null)));
        assertEquals("OK",session.act(new Action("replace_text",
            Worker.JSON.createObjectNode().put("old","A").put("new","B"),null,null)));
        assertEquals("DONE",session.act(new Action("finish",
            Worker.JSON.createObjectNode().put("summary","done"),null,null)));
    }

    /** 实测只读根目录、资源限制、无主机挂载、无外网路由及独立 HOME。 */
    @Test void parity(@TempDir Path dir)throws Exception{
        String file="src/Hello.txt",text="你好 A\n";
        var local=new Workspace(dir,file);
        local.tools.prepare(file,text);
        edit(local);
        var remote=new ContainerSession("contract",1,2);
        try{
            remote.prepare(file,text);
            edit(remote);
            var info=Worker.JSON.readTree(docker("inspect",remote.name,"--format","{{json .HostConfig}}"));
            assertEquals(1000000000L,info.get("NanoCpus").asLong());
            assertEquals(536870912,info.get("Memory").asLong());
            assertEquals(536870912,info.get("MemorySwap").asLong());
            assertEquals(128,info.get("PidsLimit").asInt());
            assertEquals("none",info.get("NetworkMode").asString());
            assertTrue(info.get("ReadonlyRootfs").asBoolean());
            assertFalse(info.get("Privileged").asBoolean());
            assertEquals("[]",docker("inspect",remote.name,"--format","{{json .Mounts}}"));
            assertEquals("isolated",docker("exec",remote.name,"bash","-c","""
                set -e
                test $(id -u) = 101
                test -d $HOME
                test ! -S /var/run/docker.sock
                test x$DB_PASSWORD$ZHIPU_API_KEY$DEVFLOW_SSH_KEY$GIT_ASKPASS = x
                test $(ls /sys/class/net) = lo
                if (echo > /dev/tcp/127.0.0.1/55437) 2>/dev/null; then exit 1; fi
                touch $HOME/marker
                echo isolated
                """));
            String patch=remote.collect();
            assertEquals(local.tools.collect(),patch);
        }finally{remote.remove();}
        var next=new ContainerSession("contract",2,1);
        try{
            next.prepare(file,"另一个任务");
            assertEquals("另一个任务",next.act(new Action("read_file",Worker.JSON.createObjectNode(),null,null)));
            docker("exec",next.name,"sh","-c","test ! -e $HOME/marker");
            System.out.println("cgroup memory.peak pids.peak memory.events="+docker("exec",next.name,
                "sh","-c","cd /sys/fs/cgroup && cat memory.peak pids.peak memory.events"));
            docker("kill",next.name);
            assertThrows(IOException.class,()->next.collect());
        }finally{new ContainerSession("contract",2,1).remove();next.remove();}
        assertTrue(docker("ps","-aq","--filter=label=devflow.instance=contract").isEmpty());
    }

    /** 同时拒绝过期结果、串任务消息、超长帧和被截断的数据。 */
    @Test void frames()throws Exception{
        var bytes=new ByteArrayOutputStream();
        new Worker.Channel(1,1,null,bytes).send("collect","old");
        for(var data:List.of(bytes.toByteArray(),new byte[Worker.LIMIT+1],new byte[]{123})){
            assertThrows(IOException.class,()->new Worker.Channel(1,2,new ByteArrayInputStream(data),null).receive());
            assertThrows(IOException.class,()->new Worker.Channel(2,1,new ByteArrayInputStream(data),null).receive());
        }
    }
}

/** 对照本机与容器工具契约，实测运行资源、代次校验和异常回收。 */
package io.devflow.worker;
import io.devflow.agent.AgentAdapter;
import io.devflow.agent.BuiltinAgentAdapter;
import io.devflow.domain.Action;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.git.Repositories;
import io.devflow.scheduler.Runner;
import io.devflow.task.PatchStats;
import io.devflow.task.Store;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.time.*;
import java.util.concurrent.*;
import reactor.core.publisher.*;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.*;
import static io.devflow.worker.ContainerSession.docker;

@org.springframework.test.context.junit.jupiter.SpringJUnitConfig(IsolationIT.Settings.class)
@org.springframework.test.context.TestPropertySource(properties="devflow.instance=contract")
class IsolationIT {
    /** 只加载执行配置，保留系统环境对默认镜像名称的覆盖。 */
    @org.springframework.boot.test.context.TestConfiguration
    @org.springframework.context.annotation.PropertySource("classpath:application.properties")
    @org.springframework.context.annotation.Import(WorkerRuntime.class)
    static class Settings {}

    @org.springframework.beans.factory.annotation.Autowired WorkerRuntime runtime;

    /** 缺少本地镜像时启动检查必须失败，禁止自动拉取或延迟到任务领取后。 */
    @Test void missingImage(){
        var error=assertThrows(IllegalStateException.class,()->
            new WorkerRuntime("contract","devflow-missing:"+UUID.randomUUID()));
        assertTrue(error.getMessage().contains("WORKER_IMAGE_UNAVAILABLE"));
    }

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
        var remote=new ContainerSession(runtime,1,2);
        try{
            remote.prepare(file,text);
            edit(remote);
            assertEquals(131072,docker("exec",remote.name,"head","-c","131072","/dev/zero").length());
            var overflow=assertThrows(IOException.class,()->docker("exec",remote.name,"head","-c","1200000","/dev/zero"));
            assertEquals("DOCKER_OUTPUT_LIMIT",overflow.getMessage());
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
                test x$DEVFLOW_TLS_PASSWORD$DEVFLOW_ADMIN_PASSWORD$DEVFLOW_SSH_PASSWORD$DEVFLOW_ASKPASS = x
                test $(ls /sys/class/net) = lo
                if (echo > /dev/tcp/127.0.0.1/55437) 2>/dev/null; then exit 1; fi
                touch $HOME/marker
                echo isolated
                """));
            String patch=remote.collect();
            assertEquals(local.tools.collect(),patch);
        }finally{remote.remove();}
        var next=new ContainerSession(runtime,2,1);
        try{
            next.prepare(file,"另一个任务");
            assertEquals("另一个任务",next.act(new Action("read_file",Worker.JSON.createObjectNode(),null,null)));
            docker("exec",next.name,"sh","-c","test ! -e $HOME/marker");
            System.out.println("cgroup memory.peak pids.peak memory.events="+docker("exec",next.name,
                "sh","-c","cd /sys/fs/cgroup && cat memory.peak pids.peak memory.events"));
            docker("kill",next.name);
            assertThrows(IOException.class,()->next.collect());
        }finally{new ContainerSession(runtime,2,1).remove();next.remove();}
        assertTrue(docker("ps","-aq","--filter=label=devflow.instance=contract").isEmpty());
    }

    /** 在容器放置真实父目录链接，写入与最终遍历都必须拒绝。 */
    @Test void linkedDirectory()throws Exception{
        for(int i=0;i<2;i++){
            var session=new ContainerSession(runtime,40+i,1);
            try{
                session.prepare(Map.of("a","text"),true);
                docker("exec",session.name,"ln","-s","/tmp/home","/tmp/task/escape");
                if(i==0){
                    var create=new Action("create_file",Worker.JSON.createObjectNode()
                        .put("path","escape/test").put("content","no"),null,null);
                    assertEquals("TOOL_DENIED",assertThrows(Failure.class,()->session.act(create)).getMessage());
                }else{
                    session.act(new Action("read_file",Worker.JSON.createObjectNode().put("path","a"),null,null));
                    session.act(new Action("finish",Worker.JSON.createObjectNode().put("summary","ok"),null,null));
                    assertEquals("DIFF_BLOCKED",assertThrows(Failure.class,session::collect).getMessage());
                }
            }finally{session.remove();}
        }
    }

    /** 走满十二轮，以多帧传回超过单帧上限的补丁，并核对正文没有截断。 */
    @Test void largePatch()throws Exception{
        var session=new ContainerSession(runtime,42,1);
        try{
            var files=new TreeMap<String,String>();
            for(int i=0;i<9;i++)files.put("file"+i,"a".repeat(32000));
            session.prepare(files,true);
            // 测试夹具模拟外部文件树变化，生产工具不开放命令。
            docker("exec",session.name,"sed","-i","s/a/b/g","/tmp/task/file0","/tmp/task/file1","/tmp/task/file2",
                "/tmp/task/file3","/tmp/task/file4","/tmp/task/file5","/tmp/task/file6","/tmp/task/file7","/tmp/task/file8");
            for(int i=0;i<11;i++)
                session.act(new Action("read_file",Worker.JSON.createObjectNode().put("path","file0"),null,null));
            session.act(new Action("finish",Worker.JSON.createObjectNode().put("summary","ok"),null,null));
            String patch=session.collect();
            assertTrue(patch.length()>Worker.LIMIT);
            assertEquals(9,PatchStats.parse(patch).size());
            assertEquals(9,patch.lines().filter(line->line.equals("+"+"b".repeat(32000))).count());
        }finally{session.remove();}
    }

    /** 暂停真实容器使读取阻塞，同时挂起停止事务，核对截止时间到达后先回收再结算。 */
    @org.junit.jupiter.api.extension.ExtendWith(org.springframework.boot.test.system.OutputCaptureExtension.class)
    @Test void blockedPipe(@TempDir Path dir,org.springframework.boot.test.system.CapturedOutput logs)throws Exception{
        var repos=new Repositories(dir.toString(),"","main");
        Repositories.git(dir,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        var input=new Command("deadline","greeting-demo","main","Greeting.java","fix","guest","builtin");
        String sha=repos.resolve(input).block();
        var store=mock(Store.class);
        var gate=Sinks.<Job>one();
        var reading=new CountDownLatch(1);
        var ended=new CountDownLatch(1);
        var session=new ContainerSession(runtime,3,1);
        var agent=new BuiltinAgentAdapter(c->reply->Mono.just(
            new Action("read_file",Worker.JSON.createObjectNode(),null,null)));
        AgentAdapter blocked=(job,workspace,events)->agent.run(job,action->{
            docker("pause",session.name);
            reading.countDown();
            try{return workspace.act(action);}
            finally{ended.countDown();}
        },events);
        var runner=new Runner(store,repos,blocked,runtime);
        // 默认只余 8 秒，显式开启 fullDeadline 时从第 0 秒开始等待完整的 300 秒。
        int budget=Boolean.getBoolean("fullDeadline")?300:8;
        Instant start=Instant.now().minusSeconds(300-budget);
        Job job=new Job(3,1,input,"LOCAL",sha,"RUNNING","PREPARE",1,1,start,start,null,null,null);
        Job stopped=new Job(3,1,input,"LOCAL",sha,"STOPPING","EDIT",2,2,start,start,"TIMEOUT",null,null);
        when(store.get(job.id())).thenReturn(Mono.just(job));
        when(store.event(any(),anyString(),anyString())).thenReturn(Mono.empty());
        when(store.event(any(),anyString(),anyString(),any())).thenReturn(Mono.empty());
        when(store.stopping(job)).thenReturn(gate.asMono());
        when(store.settle(stopped,null,"TIMEOUT")).thenReturn(Mono.empty());
        var done=runner.run(job).toFuture();
        try{
            assertTrue(reading.await(7,TimeUnit.SECONDS));
            assertTrue(ended.await(budget+5,TimeUnit.SECONDS));
            assertTrue(Duration.between(start,Instant.now()).toMillis()>=299900);
            // Docker 查询偶尔超过 100 毫秒，只在上次查询完成后采样，避免定时信号积压。
            Flux.interval(Duration.ofMillis(100)).onBackpressureDrop().concatMap(n->Mono.fromCallable(()->
                docker("ps","-aq","--filter=name=^/"+session.name+"$")).subscribeOn(Repositories.IO))
                .filter(String::isEmpty).next().block(Duration.ofSeconds(10));
            verify(store).stopping(job);
            verify(store,never()).settle(any(),any(),any());
            assertFalse(done.isDone());
            gate.tryEmitValue(stopped);
            done.get(5,TimeUnit.SECONDS);
            verify(store).settle(stopped,null,"TIMEOUT");
            assertFalse(logs.getAll().contains("onErrorDropped"));
        }finally{
            gate.tryEmitValue(stopped);
            session.remove();
            Runner.cleanup(dir).block(Duration.ofSeconds(10));
        }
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

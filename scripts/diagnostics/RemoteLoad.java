/** 在独立 JVM 中启动执行节点，用三会话实测远端心跳、持续日志与独立审查。 */
package io.devflow.diagnostics;

import io.devflow.App;
import io.devflow.domain.*;
import io.devflow.git.Repositories;
import io.devflow.model.*;
import io.devflow.task.Store;
import io.devflow.worker.*;
import java.net.*;
import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.reactive.context.ReactiveWebServerApplicationContext;
import org.springframework.context.annotation.*;
import reactor.core.publisher.*;

@Configuration(proxyBeanMethods=false)
public class RemoteLoad {
    /** 用受控延迟覆盖三分钟测量窗口，工具与审查调用仍走正式入口。 */
    @Bean @Primary ModelClient fixture(){
        return new ModelClient(){
            /** 前八轮每轮等待 25 秒，随后编辑和提交。 */
            public Session open(Command input){
                var count=new AtomicInteger();
                return reply->{
                    int step=count.incrementAndGet();
                    if(step<=8)return Mono.delay(Duration.ofSeconds(25))
                        .map(t->new Action("read_file",Worker.JSON.createObjectNode(),"glm-fixture",10));
                    return Mono.just(step==9?
                        new Action("replace_text",Worker.JSON.createObjectNode().put("old","Hello").put("new","Hi"),"glm-fixture",10):
                        new Action("finish",Worker.JSON.createObjectNode().put("summary","done"),"glm-fixture",10));
                };
            }
            /** 仅合成遗漏意见，不接受写入。 */
            public Session review(String criteria,String patch){
                return ignored->Mono.just(new Action("report",Worker.JSON.createObjectNode()
                    .put("status","FINDINGS").put("note","遗漏空白姓名"),"glm-fixture",10));
            }
        };
    }

    /** 生成临时证书，使用最小进程环境启动独立节点。 */
    static Process node(Path home,int port,String token,String id)throws Exception{
        var bin=Path.of(System.getProperty("java.home"),"bin");
        var keys=new ProcessBuilder(bin.resolve("keytool").toString(),"-genkeypair","-keyalg","EC","-alias","load",
            "-dname","CN=test","-ext","SAN=ip:127.0.0.1","-validity","1","-storetype","PKCS12",
            "-keystore",home.resolve("node.p12").toString(),"-storepass:env","TEST_PASSWORD");
        keys.environment().put("TEST_PASSWORD",token);
        if(keys.start().waitFor()!=0)throw new IllegalStateException("TLS");
        var builder=new ProcessBuilder(bin.resolve("java").toString(),"-XX:ActiveProcessorCount=2","-Xmx256m",
            "-Dloader.main=io.devflow.remote.NodeServer","-cp","server/target/devflow-1.0.0.jar",
            "org.springframework.boot.loader.launch.PropertiesLauncher");
        var env=builder.environment();
        env.keySet().removeIf(k->!Set.of("PATH","SYSTEMROOT","WINDIR","TEMP","TMP","HOME","USERPROFILE","APPDATA",
            "LOCALAPPDATA","DOCKER_CONFIG","DOCKER_CONTEXT","DOCKER_HOST").contains(k.toUpperCase(Locale.ROOT)));
        env.putAll(Map.of("NODE_ID",id,"NODE_STATE",home.resolve("state").toString(),"NODE_TOKEN",token,
            "NODE_TLS_STORE",home.resolve("node.p12").toString(),"NODE_TLS_PASSWORD",token,"NODE_PORT",""+port));
        return builder.inheritIO().start();
    }

    /** 只操作本轮创建的专用本机库，结束后关闭执行节点。 */
    public static void main(String[] args)throws Exception{
        String db=args[0];
        if(!db.matches("node_[a-f0-9]{12}"))throw new IllegalArgumentException();
        String id=db.replace('_','-'),token=UUID.randomUUID().toString();
        Path home=Files.createDirectory(Path.of(".local",db)).toAbsolutePath();
        int port;
        try(var socket=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){port=socket.getLocalPort();}
        Process worker=node(home,port,token,id);
        try(var ctx=(ReactiveWebServerApplicationContext)new SpringApplicationBuilder(App.class,RemoteLoad.class).run(
            "--server.port=0","--devflow.home="+home,"--devflow.instance=control-"+id,"--devflow.nodes.enabled=true",
            "--devflow.multi-agent=true","--devflow.nodes.urls=https://127.0.0.1:"+port,"--devflow.nodes.token="+token,
            "--devflow.nodes.trust="+home.resolve("node.p12"),"--devflow.nodes.password="+token,
            "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/"+db,"--DEVFLOW_LOCAL=","--DEVFLOW_REMOTE=","--ZHIPU_API_KEY=")){
            if(!worker.isAlive())throw new IllegalStateException("NODE");
            Repositories.git(home,"-c","protocol.file.allow=always","clone","-b","main",
                Path.of("docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
            var store=ctx.getBean(Store.class);
            var cmd=new Command(db,"greeting-demo","main","Greeting.java","load","check","builtin",null,"file",null,"builtin").validate();
            String sha=ctx.getBean(Repositories.class).resolve(cmd).block();
            var task=store.create(cmd,"LOCAL",sha).block().job();
            var job=Flux.interval(Duration.ofMillis(100)).concatMap(n->store.active()).next().block(Duration.ofSeconds(10));
            if(task.id()!=job.id())throw new IllegalStateException("SLOT");
            var builder=new ProcessBuilder("node","scripts/verify-load.mjs",""+ctx.getWebServer().getPort(),""+job.id());
            builder.environment().keySet().removeIf(k->k.startsWith("DB_")||k.equals("ZHIPU_API_KEY"));
            Process browser=builder.redirectErrorStream(true).start();
            try{
                var in=browser.inputReader();
                if(!"READY".equals(in.readLine()))throw new IllegalStateException("BROWSER");
                long start=System.nanoTime();
                for(int n=1;n<=180;n++){
                    store.event(job,"log","sample-"+n+"-"+System.currentTimeMillis()).block();
                    Thread.sleep(Math.max(0,n*1000L-(System.nanoTime()-start)/1000000));
                }
                if(!browser.waitFor(20,java.util.concurrent.TimeUnit.SECONDS))throw new IllegalStateException("TIMEOUT");
                in.lines().forEach(System.out::println);
                if(browser.exitValue()!=0)throw new IllegalStateException("LOAD");
                System.out.println("worker peak="+ContainerSession.docker("exec","devflow-"+id+"-1-1","cat","/sys/fs/cgroup/memory.peak"));
                var done=Flux.interval(Duration.ofMillis(200)).concatMap(n->store.get(job.id())).filter(Job::settled)
                    .next().block(Duration.ofSeconds(45));
                if(!"PENDING_REVIEW".equals(done.status())||done.attempt()!=1||store.active().block()!=null||
                    !"FINDINGS".equals(Worker.JSON.valueToTree(store.preview(job.id()).block().get("agentReview")).path("status").asString()))
                    throw new IllegalStateException("REVIEW");
                System.out.println("REMOTE_LOAD_OK");
            }finally{browser.destroyForcibly();}
        }finally{
            worker.destroy();
            worker.waitFor();
            // 测试在独立进程中结束，立即释放文件线程并清除本轮生成的 TLS 私钥。
            Repositories.IO.dispose();
            Files.deleteIfExists(home.resolve("node.p12"));
        }
    }
}

/** 两个隔离 HTTPS 节点共用一个数据库名额，验证执行契约、断线与恢复。 */
package io.devflow;

import io.devflow.domain.*;
import io.devflow.git.Repositories;
import io.devflow.remote.*;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;
import io.devflow.worker.*;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.reactive.context.ReactiveWebServerApplicationContext;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;

class RemoteIT {
    final String token=UUID.randomUUID().toString();
    @TempDir Path home;
    Store store;

    /** 每个节点独享容器标签与持久化代次记录。 */
    NodeServer node(String name,int port)throws Exception{
        return new NodeServer(new InetSocketAddress("127.0.0.1",port),home.resolve("test.p12"),token,token,
            home.resolve(name),new WorkerRuntime(name,"devflow-worker:i04"));
    }

    /** 等待任务进入指定状态或返回失败原因。 */
    Job await(long id,String status){
        var job=Flux.interval(Duration.ofMillis(50)).concatMap(n->store.get(id))
            .filter(j->j.settled()||j.status().equals(status)).next().block(Duration.ofSeconds(24));
        assertEquals(status,job.status(),job.reason());
        return job;
    }

    /** 同一替身在本机和容器执行相同文件动作。 */
    String reference(Job job,ToolSession tools,io.devflow.agent.AgentAdapter agent)throws Exception{
        agent.run(job,tools,call->reactor.core.publisher.Mono.empty()).block();
        return tools instanceof ContainerSession c?c.collect():((Workspace)tools).tools.collect();
    }

    /** 串行排队，断开当前节点时不能提前释放名额或把原任务分给另一节点。 */
    @Test void remote()throws Exception{
        Path p12=home.resolve("test.p12");
        var keytool=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-alias","node","-keyalg","EC","-dname","CN=test","-ext","SAN=ip:127.0.0.1",
            "-validity","1","-storetype","PKCS12","-keystore",p12.toString(),"-storepass:env","TEST_PASSWORD");
        keytool.environment().put("TEST_PASSWORD",token);
        assertEquals(0,keytool.start().waitFor());
        try(var a=node("node-a",0);var b=node("node-b",0);
            var context=(ReactiveWebServerApplicationContext)new SpringApplicationBuilder(App.class,FlowIT.Fakes.class).run(
                "--server.port=0","--devflow.multi-agent=true","--devflow.nodes.enabled=true","--devflow.nodes.token="+token,
                "--devflow.nodes.urls=https://127.0.0.1:"+a.port()+",https://127.0.0.1:"+b.port(),
                "--devflow.nodes.trust="+p12,"--devflow.nodes.password="+token,"--devflow.instance=control",
                "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test")){
            store=context.getBean(Store.class);
            var runner=context.getBean(Runner.class);
            var repo=context.getBean(Repositories.class);
            var web=LoginSession.admin("http://127.0.0.1:"+context.getWebServer().getPort()).client();
            Files.createDirectories(repo.root);
            Repositories.git(repo.root,"-c","protocol.file.allow=always","clone","-b","main",
                Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
            var ids=new ArrayList<Long>();
            for(String label:List.of("one","two","three","hang","after")){
                var c=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",label,"4 checks","builtin",null,"file",null,
                    label.equals("after")?"builtin":null).validate();
                ids.add(store.create(c,"LOCAL",repo.resolve(c).block()).block().job().id());
            }
            try{
                var samples=new ArrayList<Long>();
                for(int i=0;i<20;i++){
                    long start=System.nanoTime();
                    web.get().uri("/api/v1/tasks").exchange().expectStatus().isOk().expectBody().returnResult();
                    samples.add((System.nanoTime()-start)/1000000);
                }
                Collections.sort(samples);
                System.out.println("X03 list p95="+samples.get(18)+"ms");
                assertTrue(samples.get(18)<1000);
                Job first=await(ids.getFirst(),"PENDING_REVIEW");
                String file="Greeting.java",text=Repositories.read(repo.cache("greeting-demo"),first.sha(),file);
                var local=new Workspace(home.resolve("copy"),file);
                local.tools.prepare(file,text);
                var worker=new ContainerSession(new WorkerRuntime("contract-x03","devflow-worker:i04"),first.id(),1);
                String patch=store.diff(first.id()).block();
                try{
                    worker.prepare(file,text);
                    assertEquals(patch,reference(first,local,runner.agent));
                    assertEquals(patch,reference(first,worker,runner.agent));
                }finally{worker.remove();}
                for(int i=1;i<3;i++){
                    var job=await(ids.get(i),"PENDING_REVIEW");
                    assertEquals(patch,store.diff(job.id()).block());
                    long delay=store.db.sql("""
                        select floor(extract(epoch from (b.started_at-a.finished_at))*1000)::bigint
                        from tasks a,tasks b where a.id=:a and b.id=:b
                        """).bind("a",ids.get(i-1)).bind("b",job.id()).map(r->r.get(0,Long.class)).one().block();
                    System.out.println("X03 FIFO "+delay+"ms");
                    assertTrue(delay>=0&&delay<=3000);
                }
                store.review(first.id(),"ACCEPT","").block();
                var hanging=await(ids.get(3),"RUNNING");
                Flux.interval(Duration.ofMillis(100)).concatMap(n->store.events(hanging.id(),0))
                    .filter(e->e.call()!=null).next().block(Duration.ofSeconds(8));
                int port=b.port();
                b.close();
                Thread.sleep(3000);
                assertEquals(hanging.id(),store.active().block().id());
                assertEquals("QUEUED",store.get(ids.getLast()).block().status());
                try(var restored=node("node-b",port)){
                    assertEquals("INTERRUPTED",await(hanging.id(),"FAILED").reason());
                    await(ids.getLast(),"PENDING_REVIEW");
                    assertEquals("CLEAR",Worker.JSON.valueToTree(store.preview(ids.getLast()).block().get("agentReview")).path("status").asString());
                }
                assertThrows(Failure.class,()->store.settle(hanging,patch,null).block());
                assertThrows(Failure.class,()->store.settle(first,patch,null).block());
                assertEquals("ACCEPTED",store.get(first.id()).block().status());
                // 模拟控制面崩溃时尚未结算的租约，重走启动恢复逻辑。
                runner.pauseScheduling=true;
                var old=new Command(UUID.randomUUID().toString(),"greeting-demo","main",file,"old","four","builtin").validate();
                var pending=store.create(old,"LOCAL",first.sha()).block().job();
                var previous=store.claim().block();
                assertEquals(previous.id(),pending.id());
                store.db.sql("""
                    insert into execution_leases(task_id,attempt,node,lease,expires_at)
                    values(:id,1,:node,:lease,clock_timestamp()-interval '1 second')
                    """).bind("id",previous.id()).bind("node","https://127.0.0.1:"+a.port())
                    .bind("lease",UUID.randomUUID()).then().block();
                assertThrows(Failure.class,()->store.settle(previous,patch,null).block());
                runner.ready=false;
                assertEquals("INTERRUPTED",await(previous.id(),"FAILED").reason());
                assertEquals(1,store.get(previous.id()).block().attempt());
                assertEquals(patch,store.diff(ids.getLast()).block());
                assertEquals(2L,store.db.sql("select count(distinct node) from execution_leases where task_id between :a and :b")
                    .bind("a",first.id()).bind("b",ids.getLast()).map(r->r.get(0,Long.class)).one().block());
            }finally{
                for(long id:ids)if(store.get(id).block().status().equals("QUEUED"))store.cancel(id).block();
                Runner.cleanup(repo.root).block();
            }
        }
    }
}

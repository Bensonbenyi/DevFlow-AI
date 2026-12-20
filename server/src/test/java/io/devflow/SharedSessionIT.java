/** 在隔离 Redis 与两个真实 WebFlux 实例上复现跨节点访问、撤销和断线。 */
package io.devflow;

import io.devflow.domain.*;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.reactive.context.ReactiveWebServerApplicationContext;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import static io.devflow.worker.ContainerSession.docker;
import static org.junit.jupiter.api.Assertions.*;

class SharedSessionIT {
    /** 两个节点共用测试库，只有指定节点可以执行恢复。 */
    private ReactiveWebServerApplicationContext start(String id,int port){
        return (ReactiveWebServerApplicationContext)new SpringApplicationBuilder(App.class).run(
            "--server.port=0","--devflow.instance="+id,"--devflow.scheduler-id=x01-a",
            "--devflow.pause-scheduling=true","--devflow.home=target/x01","--devflow.shared-session="+(port>0),
            "--spring.data.redis.port="+Math.max(1,port),"--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test");
    }

    /** 为另一个实例重用相同的会话和 CSRF 头。 */
    private LoginSession peer(ReactiveWebServerApplicationContext context,LoginSession login){
        String url="http://127.0.0.1:"+context.getWebServer().getPort();
        return login==null?LoginSession.admin(url):new LoginSession(url,login.cookie(),login.token(),login.id());
    }

    /** 默认内存会话只对原实例有效。 */
    private void baseline(){
        try(var a=start("x01-a",0);var b=start("x01-b",0)){
            peer(b,peer(a,null)).client().get().uri("/api/v1/me").exchange().expectStatus().isUnauthorized();
        }
    }

    /** 比较任务、产物与审计行内容，包含过往验收结论。 */
    private String snapshot(Store store){
        return store.db.sql("""
            select concat(
              (select md5(jsonb_agg(t order by id)::text) from tasks t),
              (select md5(jsonb_agg(a order by task_id)::text) from task_artifacts a),
              (select md5(jsonb_agg(l order by id)::text) from audit_logs l))
            """).map(r->r.get(0,String.class)).one().block();
    }

    /** 清空与关闭仅针对本次生成的临时容器，始终结算测试名额。 */
    @Test void shared()throws Exception{
        baseline();
        String container=docker("run","--rm","-d","-p","127.0.0.1::6379",
            "redis@sha256:4c41cbb77010dfba6ef03ec6c76c031f898cc4e619c9223860deb1ccf8a13728");
        try{
            int port=Integer.parseInt(docker("port",container,"6379").split(":")[1]);
            try(var a=start("x01-a",port);var b=start("x01-b",port)){
                assertTrue(a.getBean(Runner.class).scheduler());
                assertFalse(b.getBean(Runner.class).scheduler());
                var first=peer(a,null);
                var other=peer(b,first).client();
                other.get().uri("/api/v1/me").exchange().expectStatus().isOk();
                var store=a.getBean(Store.class);
                var c=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","x01","check","builtin");
                var id=store.create(c.validate(),"LOCAL","f".repeat(40),first.id()).block().job().id();
                Job job=store.claim().block();
                try{
                    assertEquals(id,job.id());
                    var stream=other.get().uri("/api/v1/tasks/"+id+"/events").exchange().expectStatus().isOk()
                        .returnResult(Event.class).getResponseBody().collectList().toFuture();
                    first.client().post().uri("/api/v1/logout").exchange().expectStatus().isOk();
                    assertFalse(stream.get(3,TimeUnit.SECONDS).isEmpty());
                    other.get().uri("/api/v1/me").exchange().expectStatus().isUnauthorized();
                    var fresh=peer(a,null);
                    String before=snapshot(store);
                    docker("exec",container,"redis-cli","flushdb");
                    peer(b,fresh).client().get().uri("/api/v1/me").exchange().expectStatus().isUnauthorized();
                    var last=peer(a,null);
                    docker("stop","-t","1",container);
                    peer(b,last).client().get().uri("/api/v1/me").exchange().expectStatus().is5xxServerError();
                    assertEquals(job,store.get(id).block());
                    assertEquals(before,snapshot(store));
                }finally{store.settle(job,null,"INTERRUPTED").block();}
            }
        }finally{if(!docker("ps","-q","--filter=id="+container).isBlank())docker("rm","-f",container);}
    }
}

/** 在本轮新建的 PostgreSQL 演练库验证过期边界、权限和共享引用，绝不清理业务库。 */
package io.devflow;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.git.Repositories;
import io.devflow.identity.AccessPolicy;
import io.devflow.ops.Retention;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="migrationCheck",matches="true")
class RetentionIT {
    /** 产生可验收的独立任务，两个任务指向同一份受保护基准。 */
    Job create(Store store,String sha){
        var c=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","sample","check","builtin").validate();
        store.create(c,"LOCAL",sha).block();
        var job=store.claim().block();
        store.event(job,"log","temporary log").block();
        String patch="diff --git a/A b/A\n--- a/A\n+++ b/A\n@@ -1 +1 @@\n-x\n+y\n";
        store.settle(job,patch,null).block();
        return store.get(job.id()).block();
    }

    /** 只移动清理时钟，不修改主机时间或业务数据的时间戳。 */
    Retention at(Runner runner,Instant now){
        return new Retention(runner,Clock.fixed(now,ZoneOffset.UTC),true,7,30,1);
    }

    /** 验证先授权再报告过期，待验收任务和备份窗口保护同一个 Git 引用。 */
    @Test void retention(@TempDir Path home)throws Exception{
        String suffix=System.getProperty("migrationSuffix","");
        assertTrue(suffix.matches("_[a-f0-9]{32}"));
        Repositories.git(home,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        try(var ctx=new SpringApplicationBuilder(App.class).run("--server.port=0","--devflow.home="+home,
                "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/retention"+suffix,
                "--devflow.instance=retention-test","--devflow.pause-scheduling=true","--devflow.retention.enabled=false",
                "--ZHIPU_API_KEY=fixture","--DEVFLOW_REMOTE=","--DEVFLOW_LOCAL=")){
            String origin="http://127.0.0.1:"+((WebServerApplicationContext)ctx).getWebServer().getPort();
            var admin=LoginSession.admin(origin).client();
            var runner=ctx.getBean(Runner.class);
            var repos=runner.repos;
            var store=runner.store;
            var cmd=new Command("init","greeting-demo","main","Greeting.java","sample","check","builtin").validate();
            String sha=repos.resolve(cmd).block();
            var first=create(store,sha);
            var second=create(store,sha);
            var rejected=store.review(first.id(),"REJECT","revise","admin").block();
            var boundary=rejected.reviewedAt().plus(Duration.ofDays(7));
            var before=at(runner,boundary.minusMillis(1));
            before.sweep().block();
            before.sweep().block();
            assertNotNull(store.diff(first.id()).block());
            var due=at(runner,boundary);
            Files.createFile(home.resolve(".backup"));
            due.sweep().block();
            assertNull(store.get(first.id()).block().expiredAt());
            Files.delete(home.resolve(".backup"));
            due.sweep().block();
            due.sweep().block();
            assertNotNull(store.get(first.id()).block().expiredAt());
            assertEquals("revise",store.get(first.id()).block().comment());
            assertEquals(0,store.events(first.id(),0).filter(e->e.type().equals("log")).count().block());
            assertEquals(1,store.db.sql("select count(*) from audit_logs where action='EXPIRE'").map(r->r.get(0,Long.class)).one().block());
            assertEquals(sha,repos.retained(cmd,sha).block());
            assertNotNull(store.diff(second.id()).block());
            String url="/api/v1/tasks/"+first.id();
            for(String path:List.of("/diff","/diff?download=true","/diff?format=json"))
                admin.get().uri(url+path).exchange().expectStatus().isEqualTo(410).expectBody().jsonPath("$.code").isEqualTo("EXPIRED");
            var redo=new Command("again","greeting-demo","main","Greeting.java","sample","check","builtin","redo","file",""+first.id());
            admin.post().uri("/api/v1/tasks").bodyValue(redo).exchange().expectStatus().isEqualTo(410).expectBody().returnResult();
            String password=UUID.randomUUID().toString();
            admin.post().uri("/api/v1/admin/users").bodyValue(new AccessPolicy.Credentials("other",password))
                .exchange().expectStatus().isOk().expectBody().returnResult();
            LoginSession.login(origin,"other",password).client().get().uri(url+"/diff?download=true")
                .exchange().expectStatus().isForbidden().expectBody().returnResult();
            var accepted=store.review(second.id(),"ACCEPT","ok","admin").block();
            var later=at(runner,accepted.reviewedAt().plus(Duration.ofDays(8)));
            long stamp=repos.references.readLock();
            try{
                later.sweep().block();
                assertEquals(sha,repos.retained(cmd,sha).block());
            }finally{repos.references.unlockRead(stamp);}
            // 模拟 Git 进程留下锁文件。数据库已提交，失败后不重复产生清理审计。
            Path lock=repos.cache(cmd.repoId()).resolve("refs/keep/"+sha+".lock");
            Files.createFile(lock);
            try{
                assertThrows(RuntimeException.class,()->later.sweep().block());
                assertEquals(sha,repos.retained(cmd,sha).block());
            }finally{Files.delete(lock);}
            later.scheduled().block();
            later.sweep().block();
            assertEquals("BASE_UNAVAILABLE",assertThrows(Failure.class,()->repos.retained(cmd,sha).block()).getMessage());
            assertEquals("ACCEPTED",store.get(second.id()).block().status());
            assertEquals(2,store.db.sql("select count(*) from audit_logs where action='EXPIRE'").map(r->r.get(0,Long.class)).one().block());
            at(runner,boundary.plus(Duration.ofDays(30))).sweep().block();
            assertEquals(1,store.db.sql("select count(*) from audit_logs").map(r->r.get(0,Long.class)).one().block());
        }finally{Runner.cleanup(home.resolve("cache")).block();Runner.cleanup(home.resolve("greeting-demo")).block();}
    }
}

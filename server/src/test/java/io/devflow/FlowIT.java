/** 在独立 PostgreSQL 库中覆盖任务、事件、验收和失败清理。 */
package io.devflow;
import io.devflow.agent.BuiltinAgentAdapter;
import io.devflow.domain.Action;
import io.devflow.domain.Actor;
import io.devflow.domain.Command;
import io.devflow.domain.Event;
import io.devflow.domain.Failure;
import io.devflow.domain.Job;
import io.devflow.domain.ModelCall;
import io.devflow.git.Repositories;
import io.devflow.http.Api;
import io.devflow.http.EventStream;
import io.devflow.identity.AccessPolicy;
import io.devflow.model.GlmClient;
import io.devflow.model.ModelClient;
import io.devflow.ops.Operations;
import io.devflow.scheduler.Runner;
import io.devflow.task.PatchStats;
import io.devflow.task.Store;
import io.devflow.worker.ContainerSession;
import io.devflow.worker.FileTools;
import io.devflow.worker.Worker;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import static org.mockito.Mockito.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import org.springframework.transaction.reactive.TransactionSynchronization;
import org.springframework.transaction.reactive.TransactionSynchronizationManager;
import reactor.core.publisher.*;
import reactor.test.StepVerifier;
import static io.devflow.git.Repositories.git;
import static org.junit.jupiter.api.Assertions.*;

@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(classes=App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test","devflow.instance=flow-test","devflow.home=target/fixture","DEVFLOW_REMOTE=","ZHIPU_API_KEY=fixtureI05Credential"})
@Import(FlowIT.Fakes.class)
class FlowIT {
    /** 构造测试模型的结构化工具输出。 */
    static Action action(String name,String args){
        return new Action(name,GlmClient.JSON.readTree(args),"glm-5.3-flash",12);
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class Fakes {
        // 用测试信号控制结束时间，避免慢机器上抢占名额的断言依赖固定延迟。
        final Sinks.One<Void> allowEdit=Sinks.one(),second=Sinks.one(),third=Sinks.one();
        final AtomicInteger aborted=new AtomicInteger(),reviewCanceled=new AtomicInteger();
        volatile boolean pause;
        // 只有测试远端使用这些随机占位凭据，模拟服务端撤销与客户端换钥。
        volatile String expected=UUID.randomUUID().toString(),provided=expected;
        final AtomicInteger starts=new AtomicInteger();
        /** 暂停自动领取，便于在真实数据库独立验证领取事务回滚。 */
        @Bean @Primary Store controlled(org.springframework.r2dbc.core.DatabaseClient db,
                                       org.springframework.transaction.reactive.TransactionalOperator tx){
            return new Store(db,tx){
                /** 消息适配器也遵守测试设置的暂停点。 */
                @Override public Mono<Job> claim(long id,int attempt){return pause?Mono.empty():super.claim(id,attempt);}
                /** 测试手动领取时不让轮询器竞抢。 */
                @Override public Mono<Job> claim(){return pause?Mono.empty():super.claim();}
            };
        }
        /** 把测试远端映射为独立的临时裸仓库。 */
        @Bean @Primary Repositories fixture(){
            return new Repositories("target/fixture","https://example.invalid/demo.git","main"){
                /** 仅在测试中改用本地文件协议。 */
                @Override public void fetch(Path dir,String protocol,String url,String branch)throws Exception{
                    if(protocol.equals("https")&&!expected.equals(provided))throw new java.io.IOException("denied");
                    if(protocol.equals("https"))super.fetch(dir,"file",root.resolve("remote.git").toString(),branch);
                    else super.fetch(dir,protocol,url,branch);
                }
            };
        }
        /** 用真实 CLI 和固定 SSE 替换付费网络，校验平台剔除了外部工具。 */
        @Bean @Primary io.devflow.agent.CodexAdapter testCodex()throws Exception{
            String id="1".equals(System.getenv("P06_CLI"))?
                ContainerSession.docker("image","inspect","--format","{{.Id}}","devflow-codex:0.179.0"):"";
            return new io.devflow.agent.CodexAdapter(id,"test-only"){
                /** 仅返回独立的单文件替换，不接受模型请求中包含工具。 */
                @Override protected byte[] post(byte[] body){
                    var request=Worker.JSON.readTree(body);
                    assertFalse(request.has("tools"));
                    String source=request.toString();
                    if(source.contains("auth-fixture"))throw new Failure("CLI_AUTH");
                    if(source.contains("wait-fixture"))return Mono.<byte[]>never().block();
                    var item=Map.of("id","msg_123","type","message","role","assistant","status","completed",
                        "content",List.of(Map.of("type","output_text","annotations",List.of(),"text",
                        Worker.JSON.writeValueAsString(Map.of("content",source.contains("独立只读审查")?
                            "{\"status\":\"FINDINGS\",\"note\":\"遗漏边界\"}":"/** 测试替换。 */\nclass Greeting {}\n")))));
                    StringBuilder response=new StringBuilder();
                    for(var event:List.of(Map.of("type","response.created","response",Map.of("id","resp_123")),
                        Map.of("type","response.output_item.done","item",item,"output_index",0),
                        Map.of("type","response.completed","response",Map.of("id","resp_123","status","completed",
                            "output",List.of(item),"usage",Map.of("input_tokens",24,"output_tokens",6,"total_tokens",30)))))
                        response.append("event: ").append(event.get("type")).append("\ndata: ")
                            .append(Worker.JSON.writeValueAsString(event)).append("\n\n");
                    return response.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8);
                }
            };
        }
        /** 按输入模拟正常改码与可控异常。 */
        @Bean @Primary ModelClient mockModel(){
            return new ModelClient(){
                /** 编辑历史只属于父任务。 */
                public io.devflow.model.Session open(Command input){return editor().open(input);}
                /** 只查看候选差异和验收条件的独立替身。 */
                public io.devflow.model.Session review(String criteria,String patch){
                    if(criteria.equals("review-error"))return ignored->Mono.error(new Failure("AGENT_FAILED"));
                    if(criteria.equals("review-timeout"))return ignored->Mono.error(new java.util.concurrent.TimeoutException());
                    if(criteria.equals("review-cancel"))return ignored->Mono.<Action>never().doOnCancel(reviewCanceled::incrementAndGet);
                    assertEquals("4 checks",criteria);
                    assertTrue(patch.startsWith("diff --git a/Greeting.java"));
                    assertFalse(patch.contains("verify-ok"));
                    return ignored->Mono.just(action("report",patch.contains("isBlank")?
                        "{\"status\":\"CLEAR\",\"note\":\"已覆盖边界\"}":
                        "{\"status\":\"FINDINGS\",\"note\":\"遗漏空白姓名\"}"));
                }
            };
        }
        /** 复用历史任务的同一套工具序列。 */
        ModelClient editor(){
            return input->{
                if(input.description().startsWith("真实示例")&&"1".equals(System.getenv("P06_REAL")))
                    return new GlmClient(System.getenv("ZHIPU_API_KEY"),true).open(input);
                if(input.description().equals("fix"))starts.incrementAndGet();
                AtomicInteger step=new AtomicInteger();
                return result->{
                    int n=step.incrementAndGet();
                    if(input.directory())return Mono.just(switch(n){
                        case 1 -> action("read_file","{\"path\":\"Greeting.java\"}");
                        case 2 -> action("replace_text","{\"path\":\"Greeting.java\",\"old\":\"Hello\",\"new\":\"Hi\"}");
                        case 3 -> action("create_file","{\"path\":\"tests/T.java\",\"content\":\"class T {}\"}");
                        default -> action("finish","{\"summary\":\"done\"}");
                    });
                    if(input.description().equals("hang"))return Mono.<Action>never().doOnCancel(aborted::incrementAndGet);
                    if(input.description().equals("timeout"))return Mono.error(new java.util.concurrent.TimeoutException());
                    if(input.description().equals("escape"))return Mono.just(action("read_file","{\"path\":\"../secret\"}"));
                    // 首次故意写错，第二次可以修正，也可以保留失败版本。
                    if(input.description().startsWith("verify-")){
                        if(n==4){
                            assertTrue(result.contains("CHECK_FAILED")||result.contains("遗漏空白姓名"));
                            return Mono.just(action("read_file","{}"));
                        }
                        if(n==2)return Mono.just(action("replace_text","{\"old\":\"Hello\",\"new\":\"Hi\"}"));
                        if(n==5&&input.description().equals("verify-ok"))
                            return Mono.just(action("replace_text","{\"old\":\"Hi, \\\" + name\",\"new\":\"Hello, \\\" + (name == null || name.isBlank() ? \\\"guest\\\" : name)\"}"));
                    }
                    if(n==1||input.description().equals("loop"))return Mono.just(action("read_file","{}"));
                    if(n==2&&input.description().equals("redact"))
                        return Mono.just(new Action("replace_text",Worker.JSON.createObjectNode()
                            .put("old","Hello").put("new","token=fixtureI03Leak"),"glm-sk-fixtureI03Leak",3));
                    if(n==2&&!input.description().equals("empty")){
                        if(input.file().equals("README") && result.strip().equals("Hello World!"))
                            return Mono.just(action("replace_text","{\"old\":\"Hello World!\",\"new\":\"Hello, World!\"}"));
                        if(!result.contains(" + name + "))return Mono.error(new Failure("NOT_A"));
                        Mono<Void> gate=switch(input.description()){
                            case "fix" -> allowEdit.asMono();
                            case "second" -> second.asMono();
                            case "third" -> third.asMono();
                            default -> Mono.empty();
                        };
                        return gate.thenReturn(action("replace_text",
                            "{\"old\":\" + name + \",\"new\":\" + (name == null || name.isBlank() ? \\\"guest\\\" : name) + \"}"));
                    }
                    return Mono.just(action("finish","{\"summary\":\"done\"}"));
                };
            };
        }
    }
    @Autowired Fakes fakes;
    @Autowired Store store;
    @Autowired Repositories repos;
    @Autowired Runner runner;
    @LocalServerPort int port;
    WebTestClient web;
    /** 为测试创建独立请求号。 */
    Command command(String desc){
        return new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",desc,"4 checks","builtin");
    }
    /** 发送同源的测试写请求。 */
    WebTestClient.ResponseSpec post(String path,Object body){
        return web.post().uri("/api/v1/tasks"+path).bodyValue(body).exchange();
    }
    /** 要求新建成功并读取任务号。 */
    long create(Command c){
        return Long.parseLong(post("",c).expectStatus().isCreated().expectBody(Api.View.class).returnResult().getResponseBody().id());
    }
    /** 轮询真实数据库直到任务结束或超时。 */
    Job waitFor(long id){
        return Flux.interval(Duration.ofMillis(100)).onBackpressureDrop().concatMap(n->store.get(id))
            .filter(Job::settled).next().block(Duration.ofSeconds("1".equals(System.getenv("P06_CLI"))?100:20));
    }
    /** 等待数据库确认运行并检查唯一名额的归属。 */
    void awaitRunning(long id){
        Flux.interval(Duration.ofMillis(50)).concatMap(i->store.get(id)).filter(j->j.status().equals("RUNNING"))
            .next().block(Duration.ofSeconds(5));
        assertEquals(id,store.active().block().id());
    }
    /** 按数据库时间断言先释放后领取，且两次状态变更间隔不超过三秒。 */
    void checkHandoff(long previous,long next){
        awaitRunning(next);
        try{
            assertTrue(ContainerSession.docker("ps","-aq","--filter=label=devflow.instance=flow-test",
                "--filter=label=devflow.task="+previous).isEmpty());
        }catch(Exception e){throw new AssertionError(e);}
        long delay=store.db.sql("""
            select floor(extract(epoch from (b.started_at-a.finished_at))*1000)::bigint as ms
            from tasks a,tasks b where a.id=:a and b.id=:b
            """).bind("a",previous).bind("b",next).map(r->r.get("ms",Long.class)).one().block();
        System.out.println("FIFO "+previous+" -> "+next+" delay="+delay+"ms");
        assertTrue(delay>=0 && delay<=3000);
    }
    /** 清理本次测试隔离的 Git 文件。 */
    @AfterEach void clearFixture(){Runner.cleanup(repos.root).block(Duration.ofSeconds(10));}
    /** 在事务体已经产生结果、数据库尚未提交时暂停，独立连接可检查真实可见性。 */
    class CommitGate extends Store {
        final Sinks.One<Void> entered=Sinks.one(),release=Sinks.one();
        /** 使用与正式服务相同的连接池和事务管理器。 */
        CommitGate(){super(FlowIT.this.store.db,FlowIT.this.store.tx);}
        /** 写入事件时注册提交回调，避免在事务体内提前阻塞结果产生。 */
        @Override public Mono<Void> event(Job job,String type,String message){
            return super.event(job,type,message).then(TransactionSynchronizationManager.forCurrentTransaction()
                .doOnNext(manager->manager.registerSynchronization(new TransactionSynchronization(){
                    /** 通知测试线程已进入提交阶段，等待放行或注入失败。 */
                    @Override public Mono<Void> beforeCommit(boolean readOnly){
                        entered.tryEmitEmpty();
                        return release.asMono().timeout(Duration.ofSeconds(10));
                    }
                })).then());
        }
    }
    /** 明确检查下游首次收到值的时机，不能只检查最终完成信号。 */
    @Test void commitVisibility()throws Exception{
        for(int i=0;!runner.ready&&i<100;i++)Thread.sleep(100);
        assertTrue(runner.ready);
        fakes.pause=true;
        try{
            var input=command("commit").validate();
            var createGate=new CommitGate();
            var created=new AtomicBoolean();
            var pending=createGate.create(input,"LOCAL","a".repeat(40)).doOnNext(c->created.set(true)).toFuture();
            createGate.entered.asMono().block(Duration.ofSeconds(5));
            assertFalse(created.get());
            assertTrue(store.replay(input).blockOptional().isEmpty());
            createGate.release.tryEmitEmpty();
            long id=pending.get(5,java.util.concurrent.TimeUnit.SECONDS).job().id();
            assertEquals("QUEUED",store.get(id).block().status());

            var claimGate=new CommitGate();
            var started=new AtomicBoolean();
            var probe=new Runner(claimGate,repos,runner.agent,runner.runtime){
                /** 执行器第一次访问数据库时必须能读到占位并写入 EDIT。 */
                @Override public Mono<Void> run(Job job){
                    started.set(true);
                    Store observer=FlowIT.this.store;
                    return observer.active().switchIfEmpty(Mono.error(new AssertionError("未占位")))
                        .doOnNext(active->assertEquals(job,active))
                        .then(observer.event(job,"phase","EDIT")).then(observer.settle(job,null,"INTERRUPTED"));
                }
            };
            probe.ready=true;
            var execution=probe.tick().toFuture();
            claimGate.entered.asMono().block(Duration.ofSeconds(5));
            assertFalse(started.get());
            assertEquals("QUEUED",store.get(id).block().status());
            assertTrue(store.active().blockOptional().isEmpty());
            claimGate.release.tryEmitEmpty();
            execution.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertTrue(started.get());
            assertEquals(List.of("QUEUED","RUNNING","EDIT","FAILED / INTERRUPTED"),
                store.events(id,0).map(Event::message).collectList().block());

            var failed=new CommitGate();
            var rejected=command("rejected-commit").validate();
            failed.release.tryEmitError(new IllegalStateException("commit rejected"));
            StepVerifier.create(failed.create(rejected,"LOCAL","b".repeat(40)))
                .expectErrorMessage("commit rejected").verify(Duration.ofSeconds(5));
            assertTrue(store.replay(rejected).blockOptional().isEmpty());
        }finally{fakes.pause=false;}
    }
    /** 跨账号共享全局排位和容量。 */
    @Test void localQueueScope(){
        long before=store.list(1,1).block().total();
        String sha="a".repeat(40);
        var page=store.tx.execute(tx->{
            tx.setRollbackOnly();
            return store.create(command("other").validate(),"LOCAL",sha)
                .flatMap(other->store.db.sql("update tasks set creator_id='other' where id=:id")
                    .bind("id",other.job().id()).then())
                .then(store.create(command("visible").validate(),"LOCAL",sha))
                .then(store.list(1,10));
        }).single().block(Duration.ofSeconds(5));
        assertEquals(before+2,page.total());
        assertEquals(2,page.queued());
        assertEquals(2,page.items().getFirst().position());
        assertEquals(before,store.list(1,1).block().total());
    }
    /** 首次 Docker 回收失败时，真实数据库名额保持占用，确认无残留后才能释放。 */
    @Test void cleanupRetry()throws Exception{
        for(int i=0;!runner.ready&&i<100;i++)Thread.sleep(100);
        assertTrue(runner.ready);
        fakes.pause=true;
        var direct=new Store(store.db,store.tx);
        try{
            var created=store.create(command("cleanup").validate(),"LOCAL","a".repeat(40)).block();
            Job job=direct.claim().block();
            assertEquals(created.job().id(),job.id());
            var session=spy(new ContainerSession(runner.runtime,job.id(),job.attempt()));
            var failed=Sinks.<Void>one();
            doAnswer(call->{
                failed.tryEmitEmpty();
                throw new java.io.IOException("engine offline");
            }).doCallRealMethod().when(session).remove();
            var result=runner.finish(job,new Runner.Result(null,"AGENT_FAILED"),session.cleanup()).toFuture();
            failed.asMono().block(Duration.ofSeconds(5));
            assertEquals(job.id(),store.active().block().id());
            assertFalse(direct.lockSlot().block());
            assertFalse(result.isDone());
            result.get(10,java.util.concurrent.TimeUnit.SECONDS);
            verify(session,times(2)).remove();
            assertTrue(store.active().blockOptional().isEmpty());
            assertEquals("FAILED",store.get(job.id()).block().status());
        }finally{fakes.pause=false;}
    }

    /** 由测试夹具制造四种 Git 状态，从网页预览与下载接口核对同一份补丁。 */
    @Test void completeTree(@org.junit.jupiter.api.io.TempDir Path root)throws Exception{
        String origin="http://127.0.0.1:"+port;
        web=LoginSession.admin(origin).client();
        var baseline=Map.of("A","one\n","B","two\n","C","three\n",".gitignore","build/\n");
        Path copy=root.resolve("copy"),clean=root.resolve("clean");
        var tools=new FileTools(copy);
        tools.prepare(baseline,true);
        git(copy,"init","--template=");
        git(copy,"add",".");
        git(copy,"-c","user.name=fixture","-c","user.email=test@example.invalid","commit","-m","base");
        String sha=git(copy,"rev-parse","HEAD").strip();
        git(root,"-c","protocol.file.allow=always","clone","copy","clean");
        Files.writeString(copy.resolve("A"),"committed\n");
        git(copy,"-c","user.name=fixture","-c","user.email=test@example.invalid","commit","-am","edit");
        git(copy,"rm","B");
        Files.writeString(copy.resolve("C"),"working\n");
        Files.writeString(copy.resolve("测试 Test.java"),"test\n");
        Files.writeString(Files.createDirectory(copy.resolve("build")).resolve("log"),"ignored");
        String patch=tools.collect();
        assertFalse(patch.contains("ignored"));
        for(int i=0;!runner.ready&&i<100;i++)Thread.sleep(100);
        fakes.pause=true;
        long id;
        try{
            var cmd=new Command(UUID.randomUUID().toString(),"greeting-demo","main",null,"AC10","four",null,null,"directory");
            id=store.create(cmd.validate(),"LOCAL",sha).block().job().id();
            var job=new Store(store.db,store.tx).claim().block();
            assertEquals(id,job.id());
            store.settle(job,patch,null).block();
        }finally{fakes.pause=false;}
        String url="/api/v1/tasks/"+id+"/diff";
        web.get().uri(url+"?format=json").exchange().expectStatus().isOk().expectBody()
            .jsonPath("$.files.length()").isEqualTo(4).jsonPath("$.files[1].kind").isEqualTo("deleted")
            .jsonPath("$.files[3].path").isEqualTo("测试 Test.java").jsonPath("$.patch").isEqualTo(patch);
        byte[] bytes=web.get().uri(url+"?download=true").exchange().expectStatus().isOk()
            .expectBody().returnResult().getResponseBody();
        Files.write(root.resolve("download.patch"),bytes);
        git(clean,"apply","--check","../download.patch");
        git(clean,"apply","../download.patch");
        assertEquals("committed\n",Files.readString(clean.resolve("A")));
        assertFalse(Files.exists(clean.resolve("B")));
        assertEquals("working\n",Files.readString(clean.resolve("C")));
        assertEquals("test\n",Files.readString(clean.resolve("测试 Test.java")));
        System.out.println("AC10 #"+id+" sha="+sha+" files="+PatchStats.parse(patch));
    }

    @Autowired Api api;
    @Autowired EventStream stream;
    /** 在实库领取一次，由测试替身控制日志输出时序。 */
    Job streamJob(String name)throws Exception{
        for(int i=0;!runner.ready&&i<100;i++)Thread.sleep(100);
        assertTrue(runner.ready);
        fakes.pause=true;
        long id=store.create(command(name).validate(),"LOCAL","a".repeat(40)).block().job().id();
        var job=new Store(store.db,store.tx).claim().block();
        assertEquals(id,job.id());
        return job;
    }

    /** 通过管理接口开户，测试口令随机生成且不进入仓库。 */
    LoginSession member(WebTestClient admin,String origin,String name,String password){
        admin.post().uri("/api/v1/admin/users").bodyValue(new AccessPolicy.Credentials(name,password))
            .exchange().expectStatus().isOk().expectBody().consumeWith(result->assertNotNull(result.getResponseBody()));
        var session=LoginSession.login(origin,name,password);
        session.client().get().uri("/api/v1/options").exchange().expectStatus().isOk()
            .expectBody().jsonPath("$.repositories").isEmpty();
        admin.put().uri("/api/v1/admin/repositories/greeting-demo/members/"+session.id()).exchange().expectStatus().isOk().expectBody().consumeWith(result->assertNotNull(result.getResponseBody()));
        return session;
    }

    /** 运行中撤权后关闭订阅，旧会话、重放和重做均不能访问，其他成员仍有权。 */
    @Test void revokeRepository()throws Exception{
        String origin="http://127.0.0.1:"+port;
        var admin=LoginSession.admin(origin).client();
        String suffix=UUID.randomUUID().toString().substring(0,10);
        var a=member(admin,origin,"a"+suffix,UUID.randomUUID().toString());
        var other=member(admin,origin,"b"+suffix,UUID.randomUUID().toString());
        var b=other.client();
        String grant="/api/v1/admin/repositories/greeting-demo/members/"+a.id();
        b.delete().uri(grant).exchange().expectStatus().isForbidden().expectBody().returnResult();
        fakes.pause=true;
        var c=command("revoke").validate();
        var job=store.create(c,"LOCAL","a".repeat(40),a.id()).block().job();
        var running=new Store(store.db,store.tx).claim().block();
        try{
            assertEquals(job.id(),running.id());
            String url="/api/v1/tasks/"+job.id();
            var stream=a.client().get().uri(url+"/events").exchange().expectStatus().isOk()
                .returnResult(Event.class).getResponseBody().collectList().toFuture();
            admin.delete().uri(grant).exchange().expectStatus().isOk().expectBody().consumeWith(result->assertNotNull(result.getResponseBody()));
            assertFalse(stream.get(3,java.util.concurrent.TimeUnit.SECONDS).isEmpty());
            for(String path:List.of("","/diff","/diff?format=json","/diff?download=true","/events"))
                a.client().get().uri(url+path).exchange().expectStatus().isForbidden().expectBody().returnResult();
            for(String path:List.of("/cancel","/review"))
                a.client().post().uri(url+path).bodyValue(new io.devflow.http.ReviewApi.Review("ACCEPT","")).exchange().expectStatus().isForbidden().expectBody().returnResult();
            var redo=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",
                "redo","checks","builtin","redo","file",""+job.id());
            for(var input:List.of(c,redo,command("new")))
                a.client().post().uri("/api/v1/tasks").bodyValue(input).exchange().expectStatus().isForbidden().expectBody().returnResult();
            a.client().get().uri("/api/v1/tasks").exchange().expectStatus().isOk().expectBody().jsonPath("$.total").isEqualTo(0);
            // 模拟抓取已经完成但尚未进入入队事务，撤权后不能写入。
            var late=command("late").validate();
            StepVerifier.create(api.enqueue(late,repos.allowed(late),job.sha(),new Actor(a.id(),"a"+suffix,false,0)))
                .expectErrorMessage("FORBIDDEN").verify();
            StepVerifier.create(store.replay(late,a.id())).verifyComplete();
            var own=store.create(command("other").validate(),"LOCAL",job.sha(),other.id()).block().job();
            b.get().uri("/api/v1/tasks/"+own.id()).exchange().expectStatus().isOk().expectBody().consumeWith(result->assertNotNull(result.getResponseBody()));
            b.post().uri("/api/v1/tasks/"+own.id()+"/cancel").exchange().expectStatus().isOk().expectBody().consumeWith(result->assertNotNull(result.getResponseBody()));
            b.get().uri("/api/v1/options").exchange().expectStatus().isOk().expectBody().jsonPath("$.repositories[0].repoId").isEqualTo("greeting-demo");
        }finally{
            store.settle(running,null,"INTERRUPTED").block();
            fakes.pause=false;
        }
    }

    /** 三个真实会话覆盖摘要脱敏、跨账号拒绝、撤销长连接与恢复后重新登录。 */
    @Test void permissions()throws Exception{
        String origin="http://127.0.0.1:"+port;
        var admin=LoginSession.admin(origin).client();
        String suffix=UUID.randomUUID().toString().substring(0,10),password=UUID.randomUUID().toString();
        var a=member(admin,origin,"a"+suffix,password);
        var b=member(admin,origin,"b"+suffix,password).client();
        var anonymous=WebTestClient.bindToServer().baseUrl(origin).defaultHeader("Origin",origin).build();
        anonymous.get().uri("/api/v1/tasks").exchange().expectStatus().isUnauthorized().expectBody().returnResult();
        b.get().uri("/api/v1/admin/users").exchange().expectStatus().isForbidden().expectBody().returnResult();
        var legacy=streamJob("legacy");
        try{
            b.get().uri("/api/v1/tasks/"+legacy.id()).exchange().expectStatus().isForbidden().expectBody().returnResult();
            var job=store.create(command("private-title").validate(),"LOCAL","b".repeat(40),a.id()).block().job();
            String url="/api/v1/tasks/"+job.id();
            var queue=b.get().uri("/api/v1/tasks?view=team").exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
            assertFalse(queue.contains("private-title"));
            assertTrue(queue.contains("a"+suffix));
            for(String path:List.of("","/diff","/diff?format=json","/diff?download=true","/events"))
                b.get().uri(url+path).exchange().expectStatus().isForbidden().expectBody().returnResult();
            for(String path:List.of("/cancel","/review"))
                b.post().uri(url+path).bodyValue(new io.devflow.http.ReviewApi.Review("ACCEPT","")).exchange().expectStatus().isForbidden().expectBody().returnResult();
            anonymous.post().uri(url+"/cancel").cookie("SESSION",a.cookie()).exchange().expectStatus().isForbidden().expectBody().returnResult();
            var stream=a.client().get().uri(url+"/events").exchange().expectStatus().isOk()
                .returnResult(Event.class).getResponseBody().collectList().toFuture();
            String user="/api/v1/admin/users/"+a.id();
            admin.patch().uri(user).bodyValue(new AccessPolicy.Toggle(false)).exchange().expectStatus().isOk().expectBody().returnResult();
            assertEquals(1,stream.get(3,java.util.concurrent.TimeUnit.SECONDS).size());
            a.client().get().uri(url).exchange().expectStatus().isUnauthorized().expectBody().returnResult();
            admin.post().uri(url+"/cancel").exchange().expectStatus().isOk().expectBody().returnResult();
            var redo=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",
                "redo","checks","builtin","redo","file",""+job.id());
            b.post().uri("/api/v1/tasks").bodyValue(redo).exchange().expectStatus().isForbidden().expectBody().returnResult();
            b.get().uri("/api/v1/admin/audits").exchange().expectStatus().isForbidden().expectBody().returnResult();
            admin.post().uri("/api/v1/tasks").bodyValue(redo).exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.code").isEqualTo("BASE_UNAVAILABLE");
            admin.get().uri("/api/v1/admin/audits?taskId="+job.id()+"&actor=admin").exchange().expectStatus().isOk()
                .expectBody().jsonPath("$[0].action").isEqualTo("CANCEL");
            admin.patch().uri(user).bodyValue(new AccessPolicy.Toggle(true)).exchange().expectStatus().isOk().expectBody().returnResult();
            a.client().get().uri(url).exchange().expectStatus().isUnauthorized().expectBody().returnResult();
            LoginSession.login(origin,"a"+suffix,password).client().get().uri(url).exchange().expectStatus().isOk().expectBody().returnResult();
        }finally{
            store.settle(legacy,null,"INTERRUPTED").block();
            fakes.pause=false;
        }
    }

    /** 验证零次启动、停止占位、迟到成功和重启结算。 */
    @Test void cancelRace()throws Exception{
        Job running=streamJob("running");
        try{
            var queued=store.create(command("queued").validate(),"LOCAL","a".repeat(40)).block().job();
            for(int i=0;i<2;i++){
                var ended=store.cancel(queued.id()).block();
                assertEquals("CANCELED",ended.status());
                assertEquals(0,ended.attempt());
            }
            assertEquals("STOPPING",store.cancel(running.id()).block().status());
            var gate=Sinks.<Void>one();
            var done=runner.finish(running,new Runner.Result("late",null),gate.asMono()).toFuture();
            assertEquals(running.id(),store.active().block().id());
            gate.tryEmitEmpty();
            done.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals("CANCELED",store.get(running.id()).block().status());
            assertThrows(Failure.class,()->store.diff(running.id()).block());
            assertNull(store.active().block());
            var next=streamJob("restart");
            runner.interrupt(next).block();
            assertEquals("INTERRUPTED",store.get(next.id()).block().reason());
        }finally{fakes.pause=false;}
    }

    LoginSession subscriber;
    /** 复用同一个登录会话，避免干扰断线重连时序。 */
    synchronized LoginSession subscriber(){
        if(subscriber==null)subscriber=LoginSession.admin("http://127.0.0.1:"+port);
        return subscriber;
    }
    /** 走真实 HTTP 流，逐条解码而不聚合整个响应。 */
    Flux<Event> stream(long id,long cursor){
        return org.springframework.web.reactive.function.client.WebClient.create("http://127.0.0.1:"+port)
            .get().uri("/api/v1/tasks/"+id+"/events").cookie("SESSION",subscriber().cookie()).header("Last-Event-ID",""+cursor)
            .retrieve().bodyToFlux(Event.class);
    }

    /** 可选的 Chrome 验收与实库测试共享同一条任务时间线。 */
    Process browser(Job job,String mode)throws Exception{
        if(!"1".equals(System.getenv("I05_BROWSER")))return null;
        var process=new ProcessBuilder("node","../scripts/verify-events.mjs",""+port,""+job.id(),mode);
        process.environment().keySet().removeIf(k->k.startsWith("DB_")||k.equals("ZHIPU_API_KEY"));
        return process.redirectErrorStream(true).start();
    }

    /** 浏览器断言失败或超时都使验收失败。 */
    void checkBrowser(Process process)throws Exception{
        if(process==null)return;
        try{
            assertTrue(process.waitFor(35,java.util.concurrent.TimeUnit.SECONDS));
            String report=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0,process.exitValue(),report);
            System.out.print(report);
        }finally{process.destroyForcibly();}
    }

    /** 可选三分钟实测，独立容器保持占位，控制面替身按秒写入带时间戳的日志。 */
    @Test
    @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="I09_LOAD",matches="1")
    void threeSessions()throws Exception{
        Job job=streamJob("I09 load");
        var worker=new ContainerSession(runner.runtime,job.id(),job.attempt());
        Process browser=null;
        try{
            worker.prepare("Greeting.java","class Greeting {}");
            var builder=new ProcessBuilder("node","../scripts/verify-load.mjs",""+port,""+job.id());
            builder.environment().keySet().removeIf(k->k.startsWith("DB_")||k.equals("ZHIPU_API_KEY"));
            browser=builder.redirectErrorStream(true).start();
            var reader=browser.inputReader(java.nio.charset.StandardCharsets.UTF_8);
            var first=java.util.concurrent.CompletableFuture.supplyAsync(()->reader.lines().findFirst().orElse(""));
            assertEquals("READY",first.get(30,java.util.concurrent.TimeUnit.SECONDS));
            var waits=new ArrayList<Long>();
            var loop=new java.util.concurrent.CopyOnWriteArrayList<Long>();
            // 记录向 Netty 事件循环投递探针的排队时间，以及取还连接的往返时间。
            var pool=store.db.getConnectionFactory();
            var netty=reactor.netty.http.HttpResources.get().onServer(false);
            for(int n=1;n<=180;n++){
                long start=System.nanoTime();
                netty.execute(()->loop.add((System.nanoTime()-start)/1000));
                Mono.from(pool.create()).flatMap(c->Mono.from(c.close())).block(Duration.ofSeconds(5));
                waits.add((System.nanoTime()-start)/1000);
                store.event(job,"log","sample-"+n+"-"+System.currentTimeMillis()).block();
                Thread.sleep(Math.max(0,1000-(System.nanoTime()-start)/1000000));
            }
            assertTrue(browser.waitFor(20,java.util.concurrent.TimeUnit.SECONDS));
            String report=String.join(" ",reader.lines().toList());
            assertEquals(0,browser.exitValue(),report);
            System.out.println("I09 #"+job.id()+" "+report+" loop-p95-us="+loop.stream().sorted().toList().get(170)
                +" acquire-close-p95-us="+waits.stream().sorted().toList().get(170));
            System.out.println("I09 worker peak="+ContainerSession.docker("exec",worker.name,"cat","/sys/fs/cgroup/memory.peak"));
            assertEquals(1,store.get(job.id()).block().attempt());
        }finally{
            if(browser!=null&&browser.isAlive())browser.destroyForcibly();
            worker.cleanup().block();
            store.settle(job,null,"INTERRUPTED").block();
            fakes.pause=false;
        }
    }

    @Autowired Operations operations;
    /** 同时保持事件流和列表请求，注入首轮结算及名额读回断线，实库核对只结算一次。 */
    @Test void diagnostics()throws Exception{
        String origin="http://127.0.0.1:"+port;
        var admin=LoginSession.admin(origin).client();
        var member=member(admin,origin,"ops"+UUID.randomUUID().toString().substring(0,8),UUID.randomUUID().toString()).client();
        for(String path:List.of("health","metrics","prometheus")){
            member.get().uri("/actuator/"+path).exchange().expectStatus().isForbidden().expectBody().returnResult();
            admin.get().uri("/actuator/"+path).exchange().expectStatus().isOk().expectBody().returnResult();
        }
        var job=streamJob("storage");
        try{
            var observer=admin.get().uri("/api/v1/tasks/"+job.id()+"/events").exchange()
                .returnResult(Event.class).getResponseBody().collectList().toFuture();
            operations.sample().block();
            assertEquals(1,operations.busy.get());
            var faulty=new Store(store.db,store.tx){
                boolean unavailable=true;
                /** 模拟保存时连接丢失，下一轮补写走真实事务。 */
                @Override public Mono<Void> settle(Job j,String patch,String reason){
                    if(patch!=null)return Mono.error(new org.springframework.dao.DataAccessResourceFailureException("offline"));
                    return super.settle(j,patch,reason);
                }
                /** 首次复核失败，两秒后恢复连接。 */
                @Override public Mono<Job> active(){
                    if(!unavailable)return super.active();
                    unavailable=false;
                    return Mono.error(new org.springframework.dao.DataAccessResourceFailureException("offline"));
                }
            };
            long start=System.nanoTime();
            var completion=new Runner(faulty,repos,runner.agent,runner.runtime)
                .finish(job,new Runner.Result("candidate",null),Mono.empty()).toFuture();
            admin.get().uri("/api/v1/tasks").exchange().expectStatus().isOk().expectBody().returnResult();
            assertFalse(completion.isDone());
            completion.get(10,java.util.concurrent.TimeUnit.SECONDS);
            long elapsed=(System.nanoTime()-start)/1000000;
            observer.get(5,java.util.concurrent.TimeUnit.SECONDS);
            var done=store.get(job.id()).block();
            assertEquals("ARTIFACT_FAILED",done.reason());
            assertEquals(job.attempt(),done.attempt());
            assertEquals(1,store.events(job.id(),0).filter(e->e.message().startsWith("FAILED")).count().block());
            operations.sample().block();
            assertEquals(0,operations.busy.get());
            var report=admin.get().uri("/actuator/prometheus").exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
            for(String name:List.of("devflow_queue_depth","devflow_slot_busy","devflow_pool_acquire_seconds",
                "devflow_sse_active","devflow_cleanup_failures","http_server_requests_seconds","jvm_threads_live_threads"))
                assertTrue(report.contains(name),name);
            assertFalse(report.contains("fixtureI05Credential"));
            System.out.println("P02 db task="+job.id()+" recovery-ms="+elapsed);
            report.lines().filter(l->l.matches("(devflow_.*|jvm_threads_live_threads) [0-9.]+")).forEach(System.out::println);
        }finally{fakes.pause=false;}
    }

    /** 真实进程异常退出和保存中断均不得留下部分产物或继续占位。 */
    @Test void failureSettlement()throws Exception{
        var job=streamJob("save-failure");
        try{
            var faulty=new Store(store.db,store.tx){
                /** 插入后中断事务，验证补丁和待验收状态一起回滚。 */
                @Override public Mono<Void> artifact(long id,String patch){
                    return super.artifact(id,patch).then(Mono.error(new IllegalStateException("disk fixture")));
                }
            };
            String patch="diff --git a/A b/A\n--- a/A\n+++ b/A\n@@ -1 +1 @@\n-x\n+y\n";
            new Runner(faulty,repos,runner.agent,runner.runtime).finish(job,new Runner.Result(patch,null),Mono.empty()).block();
            assertEquals("ARTIFACT_FAILED",store.get(job.id()).block().reason());
            assertThrows(Failure.class,()->store.diff(job.id()).block());
            assertNull(store.active().block());
            var process=streamJob("process-exit");
            var worker=new ContainerSession(runner.runtime,process.id(),process.attempt());
            try{
                worker.prepare("Greeting.java","class Greeting {}");
                long killed=System.nanoTime();
                ContainerSession.docker("kill",worker.name);
                var adapter=new BuiltinAgentAdapter(c->reply->Mono.just(action("read_file","{}")));
                var failure=assertThrows(Failure.class,()->adapter.run(process,worker,call->
                    store.event(process,"log",call.summary(),call)).block(Duration.ofSeconds(5)));
                assertEquals("AGENT_FAILED",failure.getMessage());
                runner.finish(process,new Runner.Result(null,failure.getMessage()),worker.cleanup()).block();
                assertEquals("AGENT_FAILED",store.get(process.id()).block().reason());
                System.out.println("P02 worker task="+process.id()+" recovery-ms="+(System.nanoTime()-killed)/1000000);
                assertNull(store.active().block());
            }finally{worker.cleanup().block();}
        }finally{fakes.pause=false;}
    }

    /** 五个空闲订阅超过连接池上限，仍应同时收到心跳，且不占用事件序号。 */
    @Test void idleSubscribers()throws Exception{
        try{
            var job=streamJob("heartbeat");
            long start=System.nanoTime();
            var beats=Flux.range(1,5).flatMap(n->stream.events(job.id(),job.seq()).next()).collectList()
                .block(Duration.ofSeconds(24));
            assertTrue(System.nanoTime()-start>=Duration.ofSeconds(15).toNanos());
            assertEquals(5,beats.size());
            for(var beat:beats){
                assertEquals("heartbeat",beat.comment());
                assertNull(beat.id());
                assertNull(beat.data());
            }
            assertEquals(job.seq(),store.get(job.id()).block().seq());
            store.settle(job,null,"INTERRUPTED").block();
        }finally{fakes.pause=false;}
    }

    /** 第八条后断开十秒，补发与全量回放均逐项比对，并核对只领取了一次。 */
    @Test void reconnect()throws Exception{
        try{
            var job=streamJob("AC05");
            long id=job.id();
            Process chrome=browser(job,"reconnect");
            var expected=java.util.stream.IntStream.rangeClosed(1,30).mapToObj(n->"line-"+n).toList();
            var writer=Flux.interval(Duration.ofSeconds(1)).take(30)
                .concatMap(n->store.event(job,"log",expected.get(n.intValue())))
                .then(store.settle(job,"diff --git a/A b/A\n--- a/A\n+++ b/A\n@@ -1 +1 @@\n-x\n+y\n",null)).toFuture();
            // 另一订阅每读三条就断开，同一任务的写入与主订阅应不受影响。
            var churn=Flux.range(0,11).concatMap(n->stream(id,n*3).take(3)).map(Event::seq).collectList().toFuture();
            var first=stream(id,0).take(10).collectList().block(Duration.ofSeconds(16));
            assertEquals("line-8",first.getLast().message());
            Thread.sleep(10000);
            var rest=stream(id,first.getLast().seq()).collectList().block(Duration.ofSeconds(25));
            writer.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(java.util.stream.LongStream.rangeClosed(1,33).boxed().toList(),
                churn.get(5,java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(11,rest.getFirst().seq());
            assertEquals("end",rest.getLast().type());
            var all=new ArrayList<>(first);
            all.addAll(rest);
            assertEquals(expected,all.stream().filter(e->e.type().equals("log")).map(Event::message).toList());
            assertEquals(all.subList(0,all.size()-1),stream(id,0).filter(e->!e.type().equals("end"))
                .collectList().block(Duration.ofSeconds(5)));
            assertEquals(1,all.stream().filter(e->e.message().equals("RUNNING")).count());
            assertEquals(1,store.get(id).block().attempt());
            if(chrome!=null && chrome.isAlive()){
                chrome.getOutputStream().write(1);
                chrome.getOutputStream().flush();
            }
            checkBrowser(chrome);
        }finally{fakes.pause=false;}
    }

    /** 锁内截断、回滚、慢读取消与正常 HTTP 回放相互隔离。 */
    @org.junit.jupiter.api.extension.ExtendWith(OutputCaptureExtension.class)
    @Test void logBudget(CapturedOutput output)throws Exception{
        try{
            var job=streamJob("AC11");
            long id=job.id();
            String secret="fixtureI05Credential";
            var rollback=store.event(job,"log","rollback").then(Mono.error(new IllegalStateException("rollback")));
            StepVerifier.create(store.tx.transactional(rollback)).expectErrorMessage("rollback").verify();
            String prefix="<b>HTML</b> "+secret;
            store.event(job,"log",prefix).block();
            int left=2097152-"<b>HTML</b> [已脱敏]".getBytes(java.nio.charset.StandardCharsets.UTF_8).length;
            store.event(job,"log","x".repeat(left-2)).block();
            Flux.range(0,6).flatMap(n->store.event(job,"log","界"+n)).then().block();
            store.event(job,"phase","CHECK").then(store.settle(job,null,"INTERRUPTED")).block();
            var observer=spy(store);
            var slow=new EventStream(observer).events(id,0);
            StepVerifier.create(slow,1).expectNextCount(1).then(()->{
                var history=stream(id,0).collectList().block(Duration.ofSeconds(12));
                long seq=0;
                for(var e:history)if(!e.type().equals("end"))assertEquals(++seq,e.seq());
                assertEquals("end",history.getLast().type());
                assertEquals("FAILED",history.getLast().message());
                assertEquals("CHECK",history.get(history.size()-3).message());
                var logs=history.stream().filter(e->e.type().equals("log")).map(Event::message).toList();
                assertEquals("<b>HTML</b> [已脱敏]",logs.getFirst());
                assertEquals("后续日志已截断",logs.getLast());
                assertEquals(1,Collections.frequency(logs,"后续日志已截断"));
                assertEquals("x".repeat(left-2),String.join("",logs.subList(1,logs.size()-1)));
                verify(observer,times(1)).events(anyLong(),anyLong());
            }).thenCancel().verify(Duration.ofSeconds(18));
            assertEquals(1,stream(id,store.get(id).block().seq()).count().block());
            checkBrowser(browser(job,"logs"));
            assertFalse(output.getAll().contains(secret));
        }finally{fakes.pause=false;}
    }

    /** 控制面独立拒绝三种不安全产物，详情不提供入口且无法下载。 */
    @Test void blockedDownloads()throws Exception{
        var client=subscriber().client().mutate().baseUrl("http://127.0.0.1:"+port+"/api/v1/tasks").build();
        try{
            for(String patch:List.of("x".repeat(1048577),"a\0b","+fixtureI05Credential")){
                var job=streamJob("blocked");
                store.settle(job,patch,null).block();
                client.get().uri("/"+job.id()).exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.reason").isEqualTo("DIFF_BLOCKED").jsonPath("$.actions[0]").isEqualTo("redo").jsonPath("$.actions[1]").doesNotExist();
                client.get().uri("/"+job.id()+"/diff?download=true").exchange().expectStatus().isNotFound().expectBody().returnResult();
            }
        }finally{fakes.pause=false;}
    }

    /** 验证版本固定、并发、事务、回放、补丁与验收。 */
    @org.junit.jupiter.api.extension.ExtendWith(OutputCaptureExtension.class)
    @Test void lifecycle(CapturedOutput logs)throws Exception{
        String origin="http://127.0.0.1:"+port;
        web=LoginSession.admin(origin).client();
        for(String query:List.of("page=0","size=0","size=101"))
            web.get().uri("/api/v1/tasks?"+query).exchange().expectStatus().isBadRequest().expectBody()
                .jsonPath("$.code").isEqualTo("INVALID_PAGE")
                .jsonPath("$.message").isEqualTo("页码从 1 开始，每页可显示 1 到 100 条任务");
        web.get().uri("/api/v1/options").exchange().expectStatus().isOk().expectBody()
            .jsonPath("$.user").isEqualTo("admin").jsonPath("$.v").isEqualTo(1).jsonPath("$.thinking").isEqualTo(true)
            .jsonPath("$.repositories[0].path").doesNotExist();
        Path repo=repos.root.resolve("greeting-demo");
        Files.createDirectories(repos.root);
        git(repos.root,"-c","protocol.file.allow=always","clone","-b","main",Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        git(repos.root,"-c","protocol.file.allow=always","clone","--bare","-b","main",Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"remote.git");
        Path remote=repos.root.resolve("remote.git");
        Path file=repo.resolve("Greeting.java");
        String sha=git(repo,"rev-parse","HEAD").strip();
        Files.writeString(file,"dirty");
        for(int i=0;!runner.ready&&i<100;i++) Thread.sleep(100);
        assertTrue(runner.ready);
        var rollback=command("rollback").validate();
        StepVerifier.create(store.create(rollback,"LOCAL",sha).flatMap(created->store.events(created.job().id(),0).single())
            .then(Mono.error(new IllegalStateException())).as(store.tx::transactional))
            .expectError(IllegalStateException.class).verify();
        StepVerifier.create(store.replay(rollback)).verifyComplete();
        var c=command("fix");
        long before=store.list(1,1).block().total();
        // 每次都消费响应体，避免仅检查状态码时遗留 Netty 缓冲区。
        post("",new Command("bad","greeting-demo","main","Greeting.java","x",null,null)).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        for(String title:List.of("  ","字".repeat(81)))
            post("",new Command("bad","greeting-demo","main","Greeting.java","x","a",null,title)).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        post("",new Command("bad","cloud","main","Greeting.java","x","a","unknown")).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        post("",new Command("bad","https://host/repo","main","Greeting.java","x","a",null)).expectStatus().isForbidden().expectBody().jsonPath("$.code").exists();
        post("",Map.of("requestId","missing","repoId","greeting-demo","branch","main","description","x","acceptanceCriteria","a"))
            .expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_PATH");
        post("",new Command("both","greeting-demo","main","Greeting.java","x","a",null,null,"directory"))
            .expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_SCOPE");
        post("",new Command("denied","cloud","main",null,"x","a",null,null,"directory"))
            .expectStatus().isForbidden().expectBody().jsonPath("$.code").isEqualTo("REPO_DENIED");
        fakes.pause=true;
        var override=GlmClient.JSON.valueToTree(c);
        ((tools.jackson.databind.node.ObjectNode)override).put("thinking",false);
        post("",override).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        post("",new Command("oversize","greeting-demo","main","Greeting.java","fix","验".repeat(1001),null))
            .expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("INVALID_INPUT");
        var duplicates=Flux.range(0,2).flatMap(n->Mono.fromCallable(()->post("",c).expectBody(Api.View.class)
            .returnResult()).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())).collectList().block();
        assertEquals(List.of(200,201),duplicates.stream().map(r->r.getStatus().value()).sorted().toList());
        assertEquals(duplicates.getFirst().getResponseBody().id(),duplicates.getLast().getResponseBody().id());
        long id=Long.parseLong(duplicates.getFirst().getResponseBody().id());
        assertEquals(before+1,store.list(1,1).block().total());
        // 在占位和运行事件已写入、尚未提交时注入故障。
        var broken=new Store(store.db,store.tx){
            /** 让领取事务在最后一次写入后失败。 */
            @Override public Mono<Void> event(Job j,String type,String message){
                return super.event(j,type,message).then(Mono.error(new IllegalStateException("rollback")));
            }
        };
        StepVerifier.create(broken.claim()).expectError(IllegalStateException.class).verify();
        assertTrue(store.active().blockOptional().isEmpty());
        assertEquals("QUEUED",store.get(id).block().status());
        assertEquals(List.of("QUEUED"),store.events(id,0).map(Event::message).collectList().block());
        fakes.pause=false;
        awaitRunning(id);
        // 旧代次不能向当前执行写事件或补丁。
        Job current=store.get(id).block();
        Job stale=new Job(id,current.attempt()-1,c,current.source(),current.sha(),"RUNNING","PREPARE",
            current.version(),current.seq(),current.createdAt(),current.startedAt(),null,null,null);
        StepVerifier.create(store.event(stale,"log","late")).expectErrorMessage("STATE_CONFLICT").verify();
        StepVerifier.create(store.settle(stale,"late",null)).expectErrorMessage("STATE_CONFLICT").verify();
        // 成员排在管理员之前时仍按全局 FIFO 执行，取消队首不会消耗执行代次。
        var other=member(web,origin,"q"+UUID.randomUUID().toString().substring(0,8),UUID.randomUUID().toString()).client();
        long withdrawn=create(command("withdraw"));
        var next=command("second");
        long second=Long.parseLong(other.post().uri("/api/v1/tasks").bodyValue(new Command(next.requestId(),
            next.repoId(),next.branch(),next.file(),"second","4 checks","builtin","  第二项  ")).exchange()
            .expectStatus().isCreated().expectBody(Api.View.class).returnResult().getResponseBody().id());
        long third=create(command("third"));
        for(int i=0;i<2;i++)post("/"+withdrawn+"/cancel",Map.of()).expectStatus().isOk()
            .expectBody().jsonPath("$.status").isEqualTo("CANCELED");
        assertEquals(0,store.get(withdrawn).block().attempt());
        web.get().uri("/api/v1/tasks?size=2").exchange().expectStatus().isOk().expectBody()
            .jsonPath("$.capacity").isEqualTo(1).jsonPath("$.running").isEqualTo(1).jsonPath("$.queued").isEqualTo(2)
            .jsonPath("$.items[0].position").isEqualTo(2).jsonPath("$.items[1].position").isEqualTo(1)
            .jsonPath("$.items[1].title").isEqualTo("第二项");
        assertEquals(""+id,store.list(2,2).block().items().getLast().id());
        git(repo,"update-ref","refs/heads/main","refs/remotes/origin/version-b");
        post("",c).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+id);
        post("",new Command(c.requestId(),c.repoId(),c.branch(),c.file(),"fix","4 checks",null,"changed")).expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").exists();
        post("",new Command(c.requestId(),c.repoId(),c.branch(),c.file(),"different","4 checks",null)).expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").exists();
        fakes.allowEdit.tryEmitEmpty();
        Job done=waitFor(id);
        checkHandoff(id,second);
        assertEquals(1,store.list(1,1).block().items().getFirst().position());
        fakes.second.tryEmitEmpty();
        assertEquals("PENDING_REVIEW",waitFor(second).status());
        checkHandoff(second,third);
        fakes.third.tryEmitEmpty();
        assertEquals("PENDING_REVIEW",waitFor(third).status());
        assertEquals(1,fakes.starts.get());
        assertEquals(1,store.events(id,0).filter(e->e.message().equals("RUNNING")).count().block());
        assertEquals(sha,done.sha());
        assertEquals("PENDING_REVIEW",done.status(),done.reason());
        assertEquals("dirty",Files.readString(file));
        git(repo,"update-ref","refs/heads/main",sha);
        String stream=web.get().uri("/api/v1/tasks/"+id+"/events").header("Last-Event-ID","1")
            .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
        assertFalse(stream.contains("id:1\n"));assertTrue(stream.contains("id:2")&&stream.contains("event:end"));
        assertTrue(stream.contains("\"reportedModel\":\"glm-5.3-flash\""));
        var calls=store.events(id,0).filter(event->event.call()!=null).map(Event::call).collectList().block();
        assertEquals(List.of(1,1,2,2,3,3),calls.stream().map(ModelCall::step).toList());
        assertEquals(3,calls.stream().filter(call->"STARTED".equals(call.outcome())).count());
        assertEquals(36,calls.stream().map(ModelCall::totalTokens).filter(Objects::nonNull).mapToInt(Integer::intValue).sum());
        String diff=store.diff(id).block();
        assertFalse(diff.contains("version B"));
        Path verify=Files.createDirectories(repos.root.resolve("verify"));
        // 必须拥有独立的 Git 根目录，否则在产品仓库的子目录执行 apply 可能静默跳过补丁。
        git(verify,"init","--template=");
        String original=Repositories.read(repo,sha,"Greeting.java");
        Files.writeString(verify.resolve("Greeting.java"),original);
        Files.copy(Path.of("../demo/Check.java"),verify.resolve("Check.java"));
        Files.writeString(verify.resolve("change.patch"),diff);
        git(verify,"apply","--check","change.patch");git(verify,"apply","change.patch");
        assertNotEquals(original,Files.readString(verify.resolve("Greeting.java")),"补丁未实际应用");
        // 使用运行测试的同一套 JDK，限制子进程堆，避免 Windows 回退到 PATH 中的旧版 Java。
        Path bin=Path.of(System.getProperty("java.home"),"bin");
        for(var args:List.of(
                List.of(bin.resolve("javac").toString(),"-J-Xms16m","-J-Xmx96m","-encoding","UTF-8","Greeting.java","Check.java"),
                List.of(bin.resolve("java").toString(),"-Xms16m","-Xmx48m","-ea","Check"))){
            Process process=new ProcessBuilder(args).directory(verify.toFile()).redirectErrorStream(true).start();
            String output=new String(process.getInputStream().readAllBytes(),java.nio.charset.StandardCharsets.UTF_8);
            assertEquals(0,process.waitFor(),()->args.getFirst()+" "+output);
        }
        String review="/"+id+"/review";
        post(review,new io.devflow.http.ReviewApi.Review("REJECT"," ")).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        var results=Flux.merge(store.review(id,"ACCEPT","").materialize(),store.review(id,"ACCEPT","").materialize()).collectList().block();
        assertEquals(1,results.stream().filter(Signal::isOnNext).count());
        post(review,new io.devflow.http.ReviewApi.Review("REJECT","again")).expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").exists();
        var cloud=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","reject","4 checks","builtin");
        long rejected=create(cloud);
        git(remote,"update-ref","refs/heads/main","refs/heads/version-b");
        assertEquals("PENDING_REVIEW",waitFor(rejected).status());
        post("/"+rejected+"/review",new io.devflow.http.ReviewApi.Review("REJECT","needs revision")).expectStatus().isOk()
            .expectBody().jsonPath("$.status").isEqualTo("REJECTED");
        assertEquals(sha,store.get(rejected).block().sha());
        assertEquals(diff,store.diff(rejected).block());
        // 原分支已指向 B，成员重做仍然使用 A，且管理员和创建人的冲突决定只能成功一份。
        var retry=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","retry","4 checks",
            "builtin","retry","file",""+rejected);
        // 远端已预热，旧凭据必须同时阻止新建、重做，不能从缓存入队。
        String oldKey=fakes.provided;
        fakes.expected=UUID.randomUUID().toString();
        var denied=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","deny","checks","builtin");
        try{
            post("",denied).expectStatus().isBadRequest().expectBody().jsonPath("$.code").isEqualTo("FETCH_FAILED");
            post("",retry).expectStatus().isEqualTo(409).expectBody().jsonPath("$.code").isEqualTo("BASE_UNAVAILABLE");
            StepVerifier.create(store.replay(denied,LoginSession.admin(origin).id())).verifyComplete();
            StepVerifier.create(store.replay(retry,LoginSession.admin(origin).id())).verifyComplete();
            assertEquals(sha,repos.resolve(command("local")).block());
        }finally{
            fakes.provided=fakes.expected;
        }
        var session=member(web,origin,"r"+UUID.randomUUID().toString().substring(0,8),UUID.randomUUID().toString());
        var source=store.create(command("source").validate(),"LOCAL",sha,session.id()).block().job();
        assertEquals("PENDING_REVIEW",waitFor(source.id()).status());
        var memberClient=session.client();
        var race=Flux.just(web,memberClient).flatMap(client->Mono.fromCallable(()->client.post()
            .uri("/api/v1/tasks/"+source.id()+"/review").bodyValue(new io.devflow.http.ReviewApi.Review(client==web?"ACCEPT":"REJECT","check"))
            .exchange().expectBody(String.class).returnResult()).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic()))
            .collectList().block();
        assertEquals(List.of(200,409),race.stream().map(x->x.getStatus().value()).sorted().toList());
        assertTrue(race.stream().allMatch(x->x.getResponseBody().contains(store.get(source.id()).block().status())));
        long again=create(retry);
        assertEquals(sha,waitFor(again).sha());
        assertEquals(diff,store.diff(again).block());
        String evidence=store.diff(again).block()+store.events(again,0).collectList().block()
            +web.get().uri("/api/v1/admin/audits?taskId="+again).exchange().expectStatus().isOk()
                .expectBody(String.class).returnResult().getResponseBody();
        for(String key:List.of(oldKey,fakes.provided,"fixtureI05Credential"))
            assertFalse(evidence.contains(key)||logs.getAll().contains(key));
        assertEquals("REJECTED",store.get(rejected).block().status());
        post("",retry).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+again);
        web.get().uri("/api/v1/tasks/"+again+"/diff?download=true").exchange().expectStatus().isOk().expectBody().returnResult();
        web.get().uri("/api/v1/admin/audits?taskId="+again).exchange().expectStatus().isOk()
            .expectBody().jsonPath("$[0].action").isEqualTo("DOWNLOAD")
            .jsonPath("$[1].action").isEqualTo("REDO").jsonPath("$[1].sourceId").isEqualTo(""+rejected);
        git(remote,"update-ref","-d","refs/heads/main");
        var missing=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","missing","4 checks","builtin");
        post("",cloud).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+rejected);
        post("",missing).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        StepVerifier.create(store.replay(missing)).verifyComplete();
        post("",new Command("bad","cloud","main","Greeting.java","x","a","unknown")).expectStatus().isBadRequest().expectBody().jsonPath("$.code").exists();
        post("",new Command("bad","https://host/repo","main","Greeting.java","x","a",null)).expectStatus().isForbidden().expectBody().jsonPath("$.code").exists();
        web.post().uri("/api/v1/tasks").headers(h->h.set("Origin","https://untrusted.invalid"))
            .bodyValue(c).exchange().expectStatus().isForbidden().expectBody().jsonPath("$.code").exists();
        for(var entry:Map.of("redact","DIFF_BLOCKED","empty","NO_CHANGES","loop","STEP_LIMIT","escape","TOOL_DENIED","timeout","TIMEOUT").entrySet()){
            long failed=create(command(entry.getKey()));
            var failure=waitFor(failed);
            assertEquals("FAILED",failure.status());
            assertEquals(entry.getValue(),failure.reason());
            var history=store.events(failed,0).collectList().block();
            if(entry.getKey().equals("redact")){
                assertFalse(history.toString().contains("fixtureI03Leak"));
                assertFalse(web.get().uri("/api/v1/tasks/"+failed).exchange().expectStatus().isOk()
                    .expectBody(String.class).returnResult().getResponseBody().contains("fixtureI03Leak"));
                web.get().uri("/api/v1/tasks/"+failed+"/diff?download=true").exchange().expectStatus().isNotFound().expectBody().jsonPath("$.code").exists();
            }
            if(entry.getKey().equals("timeout")){
                var states=history.stream().filter(event->event.type().equals("status")).map(Event::message).toList();
                assertEquals(List.of("QUEUED","RUNNING","STOPPING / TIMEOUT","FAILED / TIMEOUT"),states);
                assertTrue(store.active().blockOptional().isEmpty());
            }
            if(Set.of("timeout","escape").contains(entry.getKey()))
                assertTrue(history.stream().anyMatch(event->event.call()!=null && event.call().step()==1 &&
                    entry.getValue().equals(event.call().outcome())));
            if(entry.getKey().equals("loop"))
                assertEquals(12,history.stream().filter(event->event.call()!=null && event.call().outcome().equals("STARTED")).count());
            web.get().uri("/api/v1/tasks/"+failed+"/diff").exchange().expectStatus().isNotFound().expectBody().jsonPath("$.code").exists();
        }
        var multi=new Command(UUID.randomUUID().toString(),"greeting-demo","main",null,"multi","two files",null,null,"directory");
        long multiId=create(multi);
        var edited=waitFor(multiId);
        assertEquals("PENDING_REVIEW",edited.status(),edited.reason());
        assertTrue(edited.input().directory());
        assertEquals(List.of("Greeting.java","tests/T.java"),PatchStats.parse(store.diff(multiId).block()).stream()
            .map(PatchStats::path).toList());
        post("",multi).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+multiId);
        // 模型还没有发出完整工具参数时取消，另用真实五秒截止时间验证停止订阅。
        long hanging=create(command("hang"));
        for(int n=0;n<150&&store.events(hanging,0).filter(e->e.call()!=null).count().block()==0;n++)Thread.sleep(100);
        post("/"+hanging+"/cancel",Map.of()).expectStatus().isOk().expectBody().jsonPath("$.status").isEqualTo("STOPPING");
        assertEquals("CANCELED",waitFor(hanging).status());
        runner.timeoutSeconds=5;
        try{assertEquals("TIMEOUT",waitFor(create(command("hang"))).reason());}
        finally{runner.timeoutSeconds=300;}
        assertEquals(2,fakes.aborted.get());
        long pending=create(command("pending"));
        assertEquals("PENDING_REVIEW",waitFor(pending).status());
        
        assertEquals(diff,store.diff(id).block());
        assertEquals("ACCEPTED",store.get(id).block().status());
        assertFalse(logs.getAll().contains("fixtureI03Leak"));
    }

    /** P05 两个历史样本对照是否遗漏空白姓名，并统计实际任务耗时与调用成本。 */
    @Test void subReview()throws Exception{
        web=LoginSession.admin("http://127.0.0.1:"+port).client();
        Files.createDirectories(repos.root);
        git(repos.root,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        var builtin=(BuiltinAgentAdapter)runner.agent;
        try{
            for(boolean enabled:List.of(false,true)){
                builtin.subAgent=enabled;
                for(String label:List.of("verify-ok","verify-fail")){
                    long start=System.nanoTime();
                    Job j=waitFor(create(command(label)));
                    assertEquals("PENDING_REVIEW",j.status(),j.reason());
                    var history=store.events(j.id(),0).collectList().block();
                    var calls=history.stream().map(Event::call).filter(Objects::nonNull)
                        .filter(call->!call.outcome().equals("STARTED")).toList();
                    assertEquals(enabled?1:0,calls.stream().filter(call->"sub_review".equals(call.tool())).count());
                    assertFalse(history.toString().contains("遗漏空白姓名"));
                    boolean fixed=store.diff(j.id()).block().contains("isBlank");
                    assertEquals(enabled&&label.equals("verify-ok"),fixed);
                    System.out.printf("X04 %s %s fixed=%s ms=%d calls=%d tokens=%d%n",enabled,label,fixed,
                        (System.nanoTime()-start)/1000000,calls.size(),calls.stream().mapToInt(ModelCall::totalTokens).sum());
                }
            }
        }finally{builtin.subAgent=false;}
    }

    /** 真实容器先失败再通过或再次失败，并按最终摘要读取验证证据。 */
    @Test void verification()throws Exception{
        web=LoginSession.admin("http://127.0.0.1:"+port).client();
        Files.createDirectories(repos.root);
        git(repos.root,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        try{
            for(String desc:List.of("unchecked","verify-ok","verify-fail")){
                runner.verifyGreeting=!desc.equals("unchecked");
                var job=waitFor(create(command(desc)));
                var history=store.events(job.id(),0).map(Event::message).collectList().block();
                assertEquals("PENDING_REVIEW",job.status(),history.toString());
                var evidence=history.stream().filter(line->line.startsWith("VERIFY ")).toList();
                assertEquals(runner.verifyGreeting?2:0,evidence.size(),history.toString());
                String summary=(String)store.preview(job.id()).block().get("verification");
                System.out.println(desc+" "+summary);
                if(!runner.verifyGreeting)assertEquals("NOT_RUN",summary);
                else{
                    assertTrue(evidence.getFirst().startsWith("VERIFY CHECK_FAILED round=1"));
                    assertEquals(evidence.getLast(),summary);
                    assertTrue(summary.startsWith(desc.equals("verify-ok")?"VERIFY PASS":"VERIFY CHECK_FAILED"));
                    assertTrue(summary.contains(job.sha())&&summary.contains(runner.runtime.imageId));
                }
                assertEquals("REJECTED",store.review(job.id(),"REJECT","重复测试").block().status());
            }
        }finally{runner.verifyGreeting=false;}
    }

    /** 构造固定两阶段请求，任务条件仍由发起人给出。 */
    Command reviewed(String label,String criteria,String author,String reader){
        return new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",label,criteria,
            author,null,"file",null,reader);
    }

    /** 测试前准备原始 P05 基准与真实登录。 */
    void prepareReview()throws Exception{
        web=LoginSession.admin("http://127.0.0.1:"+port).client();
        Files.createDirectories(repos.root);
        git(repos.root,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
    }

    /** 串行审查保留原补丁，失败可见且不会替代人工结论。 */
    @Test void multiReview()throws Exception{
        prepareReview();
        var builtin=(BuiltinAgentAdapter)runner.agent;
        var input=reviewed("verify-ok","4 checks","builtin","builtin");
        post("",input).expectStatus().isForbidden().expectBody().returnResult();
        runner.reviews.enabled=true;
        try{
            web.get().uri("/api/v1/options").exchange().expectStatus().isOk().expectBody().jsonPath("$.reviewers[0]").isEqualTo("builtin");
            for(String label:List.of("verify-ok","verify-fail")){
                long start=System.nanoTime();
                var job=waitFor(create(label.equals("verify-ok")?input:reviewed(label,"4 checks","builtin","builtin")));
                assertEquals("PENDING_REVIEW",job.status(),job.reason());
                var preview=store.preview(job.id()).block();
                var review=Worker.JSON.valueToTree(preview.get("agentReview"));
                assertEquals("FINDINGS",review.path("status").asString());
                assertFalse(preview.get("patch").toString().contains("isBlank"));
                assertEquals(3,review.path("implementation").path("calls").asInt());
                assertEquals(1,review.path("review").path("calls").asInt());
                assertEquals(12,review.path("review").path("tokens").asInt());
                System.out.println("X05 "+label+" ms="+(System.nanoTime()-start)/1000000+" "+review);
                store.review(job.id(),"REJECT","遗漏").block();
                assertThrows(Failure.class,()->store.review(job.id(),"ACCEPT","").block());
            }
            for(String mode:List.of("error","timeout","budget","cancel")){
                builtin.callLimit=mode.equals("budget")?3:12;
                long id=create(reviewed("verify-fail","review-"+mode,"builtin","builtin"));
                if(mode.equals("cancel")){
                    Flux.interval(Duration.ofMillis(100)).concatMap(t->store.events(id,0))
                        .filter(e->e.call()!=null&&"independent_review".equals(e.call().tool())).next().block(Duration.ofSeconds(12));
                    Thread.sleep(150);
                    store.cancel(id).block();
                    assertEquals("CANCELED",waitFor(id).status());
                    assertEquals(1,fakes.reviewCanceled.get());
                    assertTrue(store.active().blockOptional().isEmpty());
                    assertTrue(ContainerSession.docker("ps","-aq","--filter=label=devflow.task="+id).isBlank());
                    continue;
                }
                assertEquals("PENDING_REVIEW",waitFor(id).status());
                String status=Worker.JSON.valueToTree(store.preview(id).block().get("agentReview")).path("status").asString();
                assertEquals(Map.of("error","REVIEW_FAILED","timeout","TIMEOUT","budget","STEP_LIMIT").get(mode),status);
            }
            runner.reviews.enabled=false;
            long id=store.replay(input.validate(),LoginSession.admin("http://127.0.0.1:"+port).id()).block().job().id();
            web.get().uri("/api/v1/tasks/"+id+"/diff?format=json").exchange().expectStatus().isOk().expectBody()
                .jsonPath("$.agentReview.status").isEqualTo("FINDINGS");
            post("",input).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+id);
            var single=waitFor(create(command("normal")));
            assertFalse(store.preview(single.id()).block().containsKey("agentReview"));
        }finally{runner.reviews.enabled=false;builtin.callLimit=12;}
    }

    /** 真实 CLI 在两个角色间互换，网络出口使用固定响应，核对双方用量。 */
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="P06_CLI",matches="1")
    void externalReview()throws Exception{
        prepareReview();
        switchAgent(true);
        runner.reviews.enabled=true;
        try{
            for(String author:List.of("builtin","codex")){
                var input=reviewed("verify-fail","4 checks",author,author.equals("builtin")?"codex":"builtin");
                var job=waitFor(create(input));
                assertEquals("PENDING_REVIEW",job.status(),job.reason());
                var review=Worker.JSON.valueToTree(store.preview(job.id()).block().get("agentReview"));
                assertEquals("FINDINGS",review.path("status").asString(),review.toString());
                assertEquals(30,review.path(author.equals("codex")?"implementation":"review").path("tokens").asInt());
            }
        }finally{runner.reviews.enabled=false;switchAgent(false);}
    }

    /** 新建内置任务后按同一 SHA 重做，禁用后历史仍可访问。 */
    @Test @org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable(named="P06_CLI",matches="1")
    void codex()throws Exception{
        web=LoginSession.admin("http://127.0.0.1:"+port).client();
        Files.createDirectories(repos.root);
        git(repos.root,"-c","protocol.file.allow=always","clone","-b","main",
            Path.of("../docs/samples/i01/greeting.bundle").toAbsolutePath().toString(),"greeting-demo");
        for(int i=0;!runner.ready&&i<100;i++)Thread.sleep(100);
        String desc="1".equals(System.getenv("P06_REAL"))?"真实示例，空白用户名返回 Hello, guest!，保留其他行为":"baseline";
        var first=waitFor(create(command(desc)));
        assertEquals("PENDING_REVIEW",first.status(),first.reason());
        store.review(first.id(),"REJECT","对比").block();
        switchAgent(true);
        try{
            var redo=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","compare",
                "check","codex",null,"file",""+first.id());
            Job next=waitFor(create(redo));
            assertEquals("PENDING_REVIEW",next.status(),next.reason());
            assertEquals(first.sha(),next.sha());
            assertEquals("codex",next.input().agent());
            store.review(next.id(),"REJECT","结束对比").block();
            for(String mode:List.of("auth-fixture","cancel","timeout")){
                var test=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java",
                    mode.equals("auth-fixture")?mode:"wait-fixture","check","codex");
                if(mode.equals("timeout"))runner.timeoutSeconds=4;
                long id=create(test);
                if(mode.equals("cancel")){
                    awaitRunning(id);
                    Thread.sleep(1200);
                    post("/"+id+"/cancel",Map.of()).expectStatus().isOk();
                }
                Job ended=waitFor(id);
                assertEquals(mode.equals("cancel")?"CANCELED":mode.equals("timeout")?"TIMEOUT":"CLI_AUTH",ended.reason());
                assertTrue(store.active().blockOptional().isEmpty());
                assertTrue(ContainerSession.docker("ps","-aq","--filter=label=devflow.instance=flow-test",
                    "--filter=label=devflow.task="+id).isEmpty());
            }
            runner.timeoutSeconds=300;
            switchAgent(false);
            post("",new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","x","y","codex"))
                .expectStatus().isForbidden();
            for(var job:List.of(first,next)){
                String diff=web.get().uri("/api/v1/tasks/"+job.id()+"/diff?download=true").exchange()
                    .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
                Path patch=Files.writeString(repos.root.resolve(job.id()+".patch"),diff);
                git(repos.root.resolve("greeting-demo"),"apply","--check",patch.toString());
            }
            var last=waitFor(create(command(desc)));
            if("1".equals(System.getenv("P06_REAL"))){
                for(var job:List.of(first,last)){
                    var calls=store.events(job.id(),0).filter(e->e.call()!=null&&"OK".equals(e.call().outcome()))
                        .map(Event::call).collectList().block();
                    assertTrue(calls.stream().anyMatch(call->GlmClient.MODEL.equals(call.reportedModel())));
                    System.out.println("GLM "+job.id()+" "+calls.stream().map(ModelCall::tool).toList());
                }
            }
            assertEquals("PENDING_REVIEW",last.status(),last.reason());
            System.out.println("P06 "+first.id()+" -> "+next.id()+" -> "+last.id()+" sha="+last.sha());
        }finally{runner.timeoutSeconds=300;runner.codex.toggle(false);}
    }

    /** 使用登录管理员的真实 CSRF 会话切换适配器。 */
    void switchAgent(boolean enabled){
        web.patch().uri("/api/v1/admin/agents/codex").bodyValue(Map.of("enabled",enabled))
            .exchange().expectStatus().isOk().expectBody().jsonPath("$.enabled").isEqualTo(enabled);
    }
}

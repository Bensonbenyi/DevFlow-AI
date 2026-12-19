/** 在独立 PostgreSQL 库中覆盖任务、事件、验收和失败清理。 */
package io.devflow;

import java.nio.file.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.*;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.*;
import reactor.test.StepVerifier;
import static io.devflow.Repositories.git;
import static org.junit.jupiter.api.Assertions.*;

@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(classes=App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test","devflow.home=target/fixture","DEVFLOW_REMOTE=","ZHIPU_API_KEY="})
@Import(FlowIT.Fakes.class)
class FlowIT {
    /** 构造测试模型的结构化工具输出。 */
    static Action action(String name,String args){
        return new Action(name,GlmClient.JSON.readTree(args),"glm-5.3-flash",12);
    }
    @org.springframework.boot.test.context.TestConfiguration
    static class Fakes {
        /** 把测试远端映射为独立的临时裸仓库。 */
        @Bean @Primary Repositories fixture(){
            return new Repositories("target/fixture","https://example.invalid/demo.git","main"){
                /** 仅在测试中改用本地文件协议。 */
                @Override void fetch(Path dir,String protocol,String url,String branch)throws Exception{
                    if(protocol.equals("https"))super.fetch(dir,"file",root.resolve("remote.git").toString(),branch);
                    else super.fetch(dir,protocol,url,branch);
                }
            };
        }
        /** 按输入模拟正常改码与可控异常。 */
        @Bean @Primary ModelClient mockModel(){
            return input->{
                AtomicInteger step=new AtomicInteger();
                return result->{
                    int n=step.incrementAndGet();
                    if(input.description().equals("timeout"))return Mono.error(new java.util.concurrent.TimeoutException());
                    if(input.description().equals("escape"))return Mono.just(action("read_file","{\"path\":\"../secret\"}"));
                    if(n==1||input.description().equals("loop"))return Mono.just(action("read_file","{}"));
                    if(n==2&&!input.description().equals("empty")){
                        if(input.file().equals("README") && result.strip().equals("Hello World!"))
                            return Mono.just(action("replace_text","{\"old\":\"Hello World!\",\"new\":\"Hello, World!\"}"));
                        if(!result.contains(" + name + "))return Mono.error(new Failure("NOT_A"));
                        return Mono.delay(Duration.ofMillis(350)).thenReturn(action("replace_text",
                            "{\"old\":\" + name + \",\"new\":\" + (name == null || name.isBlank() ? \\\"guest\\\" : name) + \"}"));
                    }
                    return Mono.just(action("finish","{\"summary\":\"done\"}"));
                };
            };
        }
    }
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
        return Flux.interval(Duration.ofMillis(100)).concatMap(n->store.get(id))
            .filter(j->!j.status().equals("RUNNING")).next().block(Duration.ofSeconds(20));
    }
    /** 清理本次测试隔离的 Git 文件。 */
    @AfterEach void clearFixture(){Runner.cleanup(repos.root).block(Duration.ofSeconds(10));}
    /** 验证版本固定、并发、事务、回放、补丁与验收。 */
    @Test void lifecycle()throws Exception{
        String origin="http://127.0.0.1:"+port;
        web=WebTestClient.bindToServer().baseUrl(origin).defaultHeader("Origin",origin).responseTimeout(Duration.ofSeconds(12)).build();
        web.get().uri("/api/v1/options").exchange().expectStatus().isOk().expectBody()
            .jsonPath("$.user").isEqualTo("local").jsonPath("$.v").isEqualTo(1).jsonPath("$.thinking").isEqualTo(true)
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
        var rollback=command("rollback");
        StepVerifier.create(store.create(rollback,"LOCAL",sha).flatMap(created->store.events(created.job().id(),0).single())
            .then(Mono.error(new IllegalStateException())).as(store.tx::transactional))
            .expectError(IllegalStateException.class).verify();
        StepVerifier.create(store.replay(rollback)).verifyComplete();
        var c=command("fix");
        var override=GlmClient.JSON.valueToTree(c);
        ((tools.jackson.databind.node.ObjectNode)override).put("thinking",false);
        post("",override).expectStatus().isBadRequest();
        var duplicates=Flux.range(0,2).flatMap(n->Mono.fromCallable(()->post("",c).expectBody(Api.View.class)
            .returnResult()).subscribeOn(reactor.core.scheduler.Schedulers.boundedElastic())).collectList().block();
        assertEquals(List.of(200,201),duplicates.stream().map(r->r.getStatus().value()).sorted().toList());
        assertEquals(duplicates.getFirst().getResponseBody().id(),duplicates.getLast().getResponseBody().id());
        long id=Long.parseLong(duplicates.getFirst().getResponseBody().id());
        git(repo,"update-ref","refs/heads/main","refs/remotes/origin/version-b");
        post("",c).expectStatus().isOk().expectBody().jsonPath("$.id").isEqualTo(""+id);
        post("",command("busy")).expectStatus().isEqualTo(409);
        post("",new Command(c.requestId(),c.repoId(),c.branch(),c.file(),"different","4 checks",null)).expectStatus().isEqualTo(409);
        Job done=waitFor(id);
        assertEquals(sha,done.sha());
        assertEquals("PENDING_REVIEW",done.status(),done.reason());
        assertEquals("dirty",Files.readString(file));
        git(repo,"update-ref","refs/heads/main",sha);
        String stream=web.get().uri("/api/v1/tasks/"+id+"/events").header("Last-Event-ID","1")
            .exchange().expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
        assertFalse(stream.contains("id:1\n"));assertTrue(stream.contains("id:2")&&stream.contains("event:end"));
        String diff=store.diff(id).block();
        assertFalse(diff.contains("version B"));
        Path verify=Files.createDirectories(repos.root.resolve("verify"));
        Files.writeString(verify.resolve("Greeting.java"),Repositories.read(repo,sha,"Greeting.java"));
        Files.copy(Path.of("../demo/Check.java"),verify.resolve("Check.java"));
        Files.writeString(verify.resolve("change.patch"),diff);
        git(verify,"apply","--check","change.patch");git(verify,"apply","change.patch");
        for(var args:List.of(List.of("javac","Greeting.java","Check.java"),List.of("java","-ea","Check")))
            assertEquals(0,new ProcessBuilder(args).directory(verify.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD).start().waitFor());
        String review="/"+id+"/review";
        post(review,new Api.Review("REJECT"," ")).expectStatus().isBadRequest();
        var results=Flux.merge(store.review(id,"ACCEPT","").materialize(),store.review(id,"ACCEPT","").materialize()).collectList().block();
        assertEquals(1,results.stream().filter(Signal::isOnNext).count());
        post(review,new Api.Review("REJECT","again")).expectStatus().isEqualTo(409);
        var cloud=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","reject","4 checks","builtin");
        long rejected=create(cloud);
        git(remote,"update-ref","refs/heads/main","refs/heads/version-b");
        assertEquals("PENDING_REVIEW",waitFor(rejected).status());
        post("/"+rejected+"/review",new Api.Review("REJECT","needs revision")).expectStatus().isOk();
        assertEquals(sha,store.get(rejected).block().sha());
        assertEquals(diff,store.diff(rejected).block());
        git(remote,"update-ref","-d","refs/heads/main");
        var missing=new Command(UUID.randomUUID().toString(),"cloud","main","Greeting.java","missing","4 checks","builtin");
        post("",missing).expectStatus().isBadRequest();
        StepVerifier.create(store.replay(missing)).verifyComplete();
        post("",new Command("bad","cloud","main","Greeting.java","x","a","unknown")).expectStatus().isBadRequest();
        post("",new Command("bad","https://host/repo","main","Greeting.java","x","a",null)).expectStatus().isForbidden();
        web.post().uri("/api/v1/tasks").headers(h->h.set("Origin","https://untrusted.invalid"))
            .bodyValue(c).exchange().expectStatus().isForbidden();
        for(var entry:Map.of("empty","NO_CHANGES","loop","STEP_LIMIT","escape","TOOL_DENIED","timeout","TIMEOUT").entrySet()){
            long failed=create(command(entry.getKey()));
            assertEquals(entry.getValue(),waitFor(failed).reason());
            if(entry.getKey().equals("timeout"))
                assertTrue(store.events(failed,0).any(event->event.message().equals("STOPPING / TIMEOUT")).block());
            web.get().uri("/api/v1/tasks/"+failed+"/diff").exchange().expectStatus().isNotFound();
        }
        long pending=create(command("pending"));
        assertEquals("PENDING_REVIEW",waitFor(pending).status());
        
        assertEquals(diff,store.diff(id).block());
        assertEquals("ACCEPTED",store.get(id).block().status());
    }
}

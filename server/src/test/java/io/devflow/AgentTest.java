/** 用本机协议替身验证模型流、取消和工具边界。 */
package io.devflow;
import io.devflow.agent.*;
import io.devflow.http.TaskErrors;
import io.devflow.worker.Workspace;
import io.devflow.domain.Action;
import io.devflow.domain.Actor;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.git.Repositories;
import io.devflow.http.Api;
import io.devflow.identity.AccessPolicy;
import io.devflow.model.GlmClient;
import io.devflow.model.ModelClient;
import io.devflow.model.Session;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;
import io.devflow.worker.FileTools;
import io.devflow.worker.WorkerRuntime;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.file.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import tools.jackson.databind.JsonNode;
import static org.junit.jupiter.api.Assertions.*;

class AgentTest {
    Command command=new Command("1","greeting-demo","main","Greeting.java","fix","guest","builtin");

    /** 旧客户端从去空白后的说明派生标题，截断时保持完整 Unicode 字符。 */
    @Test void legacyTitle(){
        String name="文".repeat(79)+"🌱";
        var input=new Command("legacy","r","main","f","  "+name+"尾  "," pass ",null).validate();
        assertEquals(name,input.title());
        assertEquals("pass",input.acceptanceCriteria());
        assertThrows(Failure.class,()->new Command("x","r","main","f","d","a",null,"password=example").validate());
    }

    /** 核对分片、思考上下文和工具 ID，拒绝未完整结束的响应。 */
    @Test void streamProtocol()throws Exception{
        List<JsonNode> requests=new CopyOnWriteArrayList<>();
        var partial=new CountDownLatch(1);
        var resume=new CountDownLatch(1);
        var finished=new CountDownLatch(1);
        HttpServer mock=HttpServer.create(new InetSocketAddress("127.0.0.1",0),0);
        mock.createContext("/api/paas/v4/chat/completions",exchange->{
            try(exchange){
                requests.add(GlmClient.JSON.readTree(exchange.getRequestBody().readAllBytes()));
                int i=requests.size();
                String chunk="data: {\"id\":\"mock\",\"object\":\"chat.completion.chunk\",\"created\":1760000000,\"model\":\"glm-5.3-flash\",\"choices\":[{\"index\":0,";
                String body=chunk+"\"delta\":{\"role\":\"assistant\",\"reasoning_content\":\"PRIVATE_\"}}]}\n\n"+
                    chunk+"\"delta\":{\"reasoning_content\":\"MARKER\",\"tool_calls\":[{\"index\":0,\"id\":\"id"+i+"\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{\"}}]}}]}\n\n"+
                    chunk+"\"delta\":{\"tool_calls\":[{\"index\":0,\"function\":{\"arguments\":\"}\"}}]}}]}\n\n";
                if(i==7){
                    exchange.sendResponseHeaders(401,-1);
                    return;
                }
                if(i==4)body=chunk+"\"delta\":{\"role\":\"assistant\",\"content\":\"text only\"}}]}\n\n";
                if(i==5)body+=chunk+"\"delta\":{\"tool_calls\":[{\"index\":1,\"id\":\"extra\",\"type\":\"function\",\"function\":{\"name\":\"read_file\",\"arguments\":\"{}\"}}]}}]}\n\n";
                if(i==6)body=body.replace("\"arguments\":\"}\"","\"arguments\":\"wrong}\"");
                if(i!=3)body+=chunk+"\"finish_reason\":\"tool_calls\",\"delta\":{}}],\"usage\":{\"prompt_tokens\":1,\"completion_tokens\":2,\"total_tokens\":3}}\n\n";
                body+="data: [DONE]\n\n";
                exchange.getResponseHeaders().set("Content-Type","text/event-stream");
                exchange.sendResponseHeaders(200,body.length());
                if(i==8){
                    // 先发送左花括号，等待客户端取消才尝试写完整参数和结束帧。
                    int split=body.indexOf("data: ",body.indexOf("data: ",1)+1);
                    exchange.getResponseBody().write(body.substring(0,split).getBytes());
                    exchange.getResponseBody().flush();
                    partial.countDown();
                    try{
                        resume.await(5,TimeUnit.SECONDS);
                        exchange.getResponseBody().write(body.substring(split).getBytes());
                    }catch(InterruptedException interrupted){Thread.currentThread().interrupt();}
                    finally{finished.countDown();}
                }else exchange.getResponseBody().write(body.getBytes());
            }
        });
        mock.start();
        try{
            var model=GlmClient.build("fake","http://127.0.0.1:"+mock.getAddress().getPort()+"/api/paas/v4");
            var session=GlmClient.session(model,command);
            for(int i=0;i<2;i++){
                Action action=session.next("result").block(Duration.ofSeconds(10));
                assertEquals("read_file",action.name());
                assertEquals("glm-5.3-flash",action.model());
                assertEquals("{}",action.args().toString());
                assertFalse(action.toString().contains("PRIVATE"));
            }
            var second=requests.get(1);
            assertEquals("PRIVATE_MARKER",second.at("/messages/2/reasoning_content").asString());
            assertEquals("id1",second.at("/messages/3/tool_call_id").asString());
            StepVerifier.create(session.next("result")).expectErrorMessage("AGENT_FAILED").verify(Duration.ofSeconds(10));
            for(int i=4;i<=6;i++){
                StepVerifier.create(GlmClient.session(model,command).next(""))
                    .expectErrorMessage("AGENT_FAILED").verify(Duration.ofSeconds(10));
            }
            // 用真实 SDK 的认证错误验证失败路径，任何失败帧都不应触发工具。
            var directory=GlmClient.build("fake","http://127.0.0.1:"+mock.getAddress().getPort()+"/api/paas/v4",true);
            var denied=GlmClient.session(directory,command);
            var calls=new AtomicInteger();
            StepVerifier.create(new BuiltinAgentAdapter(c->denied).round(denied,a->{
                calls.incrementAndGet();
                return "OK";
            },call->Mono.empty(),1,"")).expectErrorMessage("AGENT_FAILED").verify(Duration.ofSeconds(10));
            assertEquals(0,calls.get());
            assertEquals(7,requests.size());
            for(var r:requests){
                assertEquals("enabled",r.at("/thinking/type").asString());
                assertFalse(r.at("/thinking/clear_thinking").asBoolean());
                assertEquals("glm-5.3-flash",r.get("model").asString());
                assertTrue(r.get("tool_stream").asBoolean()&&r.get("stream").asBoolean());
                assertEquals(r==requests.getLast()?6:3,r.get("tools").size());
            }
            // 取消后不应重新订阅，迟到的剩余分片也不应调用任何文件工具。
            var incomplete=GlmClient.session(model,command);
            var pending=new BuiltinAgentAdapter(c->incomplete).round(incomplete,a->{
                calls.incrementAndGet();
                return "OK";
            },call->Mono.empty(),1,"").toFuture();
            assertTrue(partial.await(5,TimeUnit.SECONDS));
            assertTrue(pending.cancel(true));
            resume.countDown();
            assertTrue(finished.await(5,TimeUnit.SECONDS));
            assertEquals(8,requests.size());
            assertEquals(0,calls.get());
        }finally{resume.countDown();mock.stop(0);}
    }
    /** 使用虚拟时间检查超时和取消传播。 */
    @Test void limits(){
        assertThrows(Failure.class,()->new GlmClient("",false));
        AtomicBoolean cancelled=new AtomicBoolean();
        var subscriptions=new AtomicInteger();
        Session never=result->Mono.<Action>never().doOnSubscribe(subscription->subscriptions.incrementAndGet())
            .doOnCancel(()->cancelled.set(true));
        var agent=new BuiltinAgentAdapter(c->never);
        StepVerifier.withVirtualTime(()->agent.round(never,null,call->Mono.empty(),1,""))
            .thenAwait(Duration.ofSeconds(61)).expectErrorMessage("TIMEOUT").verify();
        assertTrue(cancelled.getAndSet(false));
        // 等开始事件完成并真正订阅模型流后再取消，避免仅取消事件写入。
        StepVerifier.create(agent.round(never,null,call->Mono.empty(),1,""))
            .then(()->assertEquals(2,subscriptions.get())).thenCancel().verify();
        assertTrue(cancelled.get());
    }
    /** 验收条件与说明分别按 1,000 和 4,000 个 UTF-16 单元校验，与浏览器一致。 */
    @Test void inputLimits(){
        String description="说".repeat(4000),criteria="验".repeat(1000);
        assertEquals(criteria,new Command("1","r","main","f",description,criteria,null).validate().acceptanceCriteria());
        for(String invalid:List.of("", "  ",criteria+"超"))
            assertThrows(Failure.class,()->new Command("1","r","main","f",description,invalid,null).validate());
        assertThrows(Failure.class,()->new Command("1","r","main","f",description+"超",criteria,null).validate());
    }

    /** 清理必须等待在途写入，关闭后重试也不能重建已经回收的目录。 */
    @Test void workspaceClose(@TempDir Path root)throws Exception{
        var workspace=new Workspace(Files.createDirectory(root.resolve("work")),"a.txt");
        var entered=new CountDownLatch(1);
        var release=new CountDownLatch(1);
        var closing=new CountDownLatch(1);
        try(var pool=Executors.newVirtualThreadPerTaskExecutor()){
            var writer=pool.submit(()->workspace.access(()->{
                entered.countDown();
                assertTrue(release.await(5,TimeUnit.SECONDS));
                return Files.writeString(workspace.file,"done");
            }));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            var cleaner=pool.submit(()->{
                closing.countDown();
                workspace.close();
                Runner.cleanup(workspace.dir).block(Duration.ofSeconds(5));
            });
            assertTrue(closing.await(5,TimeUnit.SECONDS));
            assertThrows(TimeoutException.class,()->cleaner.get(100,TimeUnit.MILLISECONDS));
            release.countDown();
            assertEquals(workspace.file,writer.get());
            cleaner.get();
            assertThrows(InterruptedException.class,()->workspace.access(()->Files.createDirectories(workspace.dir)));
            assertFalse(Files.exists(workspace.dir));
        }
    }

    /** 核对未预期异常不会把内部异常正文返回给调用方。 */
    @Test void unexpectedError(){
        var response=new TaskErrors().error(new NullPointerException("private input"));
        assertEquals(500,response.getStatusCode().value());
        assertEquals("INTERNAL_ERROR",response.getBody().get("code"));
        assertFalse(response.getBody().toString().contains("private input"));
    }
    /** 用不可达的 R2DBC 地址验证创建失败时不会获取仓库或写本地文件。 */
    @Test void offline(@TempDir Path dir){
        var factory=io.r2dbc.spi.ConnectionFactories.get("r2dbc:postgresql://offline@127.0.0.1:1/offline");
        var store=new Store(org.springframework.r2dbc.core.DatabaseClient.create(factory),
            org.springframework.transaction.reactive.TransactionalOperator.create(
                new org.springframework.r2dbc.connection.R2dbcTransactionManager(factory)));
        var repos=new Repositories(dir.resolve("unused").toString(),"","main");
        ModelClient model=new FlowIT.Fakes().mockModel();
        var runner=new Runner(store,repos,new BuiltinAgentAdapter(model),org.mockito.Mockito.mock(WorkerRuntime.class));
        runner.ready=true;
        var policy=new AccessPolicy(store);
        var auth=policy.context(new Actor("test","tester",false,0)).getAuthentication();
        var client=org.springframework.test.web.reactive.server.WebTestClient
            .bindToController(new Api(store,repos,runner,model))
            .controllerAdvice(new TaskErrors()).webFilter((exchange,chain)->chain.filter(exchange).contextWrite(
                org.springframework.security.core.context.ReactiveSecurityContextHolder.withAuthentication(auth))).build();
        client.post().uri("/api/v1/tasks").bodyValue(command).exchange()
            .expectStatus().isEqualTo(503).expectBody().jsonPath("$.code").isEqualTo("UNAVAILABLE");
        assertFalse(Files.exists(repos.root));
    }

    /** 使用真实 Git 索引验证大小、编码、链接和敏感内容检查。 */
    @Test void blobs(@TempDir Path dir)throws Exception{
        Path repo=Files.createDirectory(dir.resolve("guard"));
        try{
            Repositories.git(repo,"init","--template=");
            Files.writeString(repo.resolve("large"),"x".repeat(32769));
            Files.writeString(repo.resolve("secret.txt"),"token=fixture-private");
            Files.write(repo.resolve("bad"),new byte[]{(byte)255});
            Files.writeString(repo.resolve("target"),"../outside");
            Repositories.git(repo,"add",".");
            String blob=Repositories.git(repo,"rev-parse",":target").strip();
            Repositories.git(repo,"update-index","--add","--cacheinfo","120000,"+blob+",link");
            String tree=Repositories.git(repo,"write-tree").strip();
            for(var entry:Map.of("large","FILE_TOO_LARGE","bad","INVALID_FILE","link","INVALID_FILE",
                    "secret.txt","SENSITIVE_CONTENT").entrySet()){
                var failure=assertThrows(Failure.class,()->Repositories.read(repo,tree,entry.getKey()));
                assertEquals(entry.getValue(),failure.getMessage());
            }
        }finally{Runner.cleanup(repo).block(Duration.ofSeconds(10));}
    }
    /** 验证路径、凭据、工具和远程协议限制。 */
    @Test void guards(@TempDir Path dir)throws Exception{
        Path file=Files.writeString(dir.resolve("a"),"aaaa");
        var replace=FlowIT.action("replace_text","{\"old\":\"aa\",\"new\":\"x\"}");
        assertThrows(Failure.class,()->FileTools.execute(file,replace,false));
        assertEquals("NO_MATCH",FileTools.execute(file,replace,true));
        assertEquals("aaaa",Files.readString(file));
        assertThrows(Failure.class,()->Command.safe("api_key=mock-private-value"));
        for(String path:List.of("../outside","C:/root","a/.git/config","dir//a","NUL","x.pem","file:stream"))
            assertThrows(Failure.class,()->new Command("x","r","b",path,"d","a",null).validate());
        for(String url:List.of("http://host/repo","https://key@host/repo","ssh://git:pass@host/repo"))
            assertThrows(Failure.class,()->new Repositories(dir.toString(),url,"main"));
        for(String url:List.of("https://127.0.0.1:1/repo","ssh://git@127.0.0.1:1/repo")){
            var repo=new Repositories(dir.toString(),url,"main");
            StepVerifier.create(repo.resolve(new Command("x","cloud","main","a","d","a",null)))
                .expectErrorMessage("FETCH_FAILED").verify(Duration.ofSeconds(15));
        }
    }
}

/** 显式启用的 GitHub 临时分支验收，只推送两个已公开的历史提交。 */
package io.devflow;
import io.devflow.domain.Action;
import io.devflow.domain.Command;
import io.devflow.domain.Job;
import io.devflow.git.Repositories;
import io.devflow.http.Api;
import io.devflow.model.ModelClient;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;
import io.devflow.worker.Worker;

import java.nio.file.Path;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import org.springframework.test.web.reactive.server.WebTestClient;
import reactor.core.publisher.*;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="cloudIsolation",matches="true")
@SpringBootTest(classes=App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test",
        "devflow.instance=cloud-test","ZHIPU_API_KEY="})
@Import(CloudIsolationIT.Cloud.class)
@org.springframework.test.annotation.DirtiesContext
class CloudIsolationIT {
    static final String URL="https://github.com/Bensonbenyi/DevFlow-AI.git";
    static final String A="47d085f67e8cf90efe95607810b643456ba6215c", B="46255341c47c9056ce093ee8d06afd0223d6c967";
    static final String BRANCH="codex/i03-"+UUID.randomUUID();
    static final String REF="refs/heads/"+BRANCH;

    @org.springframework.boot.test.context.TestConfiguration
    static class Cloud {
        volatile boolean deny;
        final Sinks.One<Void> occupied=Sinks.one(),release=Sinks.one();

        /** 认证失败用例在同一个已预热的 HTTPS 仓库提交无效凭据。 */
        @Bean @Primary Repositories repository(){
            return new Repositories("target/cloud-test",URL,BRANCH){
                /** 成功场景走正式抓取逻辑。 */
                @Override public void fetch(Path dir,String protocol,String url,String branch)throws Exception{
                    if(deny)git(dir,"-c","protocol.https.allow=always","-c",
                        "http.extraHeader=Authorization: Basic ZGV2ZmxvdzppbnZhbGlk","fetch","--depth=1",url,branch);
                    else super.fetch(dir,protocol,url,branch);
                }
            };
        }

        /** 只有 A 包含待替换的完整命令。 */
        @Bean @Primary ModelClient model(){
            return input->result->{
                if(input.description().equals("hold")&&result.isEmpty()){
                    occupied.tryEmitEmpty();
                    return release.asMono().thenReturn(new Action("read_file",Worker.JSON.createObjectNode(),null,1));
                }
                return Mono.just(switch(result){
                case "" -> new Action("read_file",Worker.JSON.createObjectNode(),null,1);
                case "OK" -> new Action("finish",Worker.JSON.createObjectNode().put("summary","done"),null,1);
                default -> new Action("replace_text",Worker.JSON.createObjectNode()
                    .put("old","clean verify dependency:tree").put("new","verify dependency:tree # "+input.repoId()),null,1);
                });
            };
        }
    }

    /** 用租约保护临时分支，遇到外部改动时拒绝覆盖或删除。 */
    void push(String expected,String target)throws Exception{
        Process p=new ProcessBuilder("git","push","--force-with-lease="+REF+":"+expected,URL,target+":"+REF)
            .inheritIO().start();
        if(!p.waitFor(60,TimeUnit.SECONDS)){p.destroyForcibly();fail("push timeout");}
        assertEquals(0,p.exitValue());
    }

    /** 每次提交使用新请求号，排除幂等重放。 */
    Command input(String repo,String description){
        return new Command(UUID.randomUUID().toString(),repo,repo.equals("cloud")?BRANCH:"main",
            "scripts/verify.ps1",description,"verify",null);
    }

    /** 读取 API 返回的入队快照。 */
    long enqueue(WebTestClient web,Command command){
        var view=web.post().uri("/api/v1/tasks").bodyValue(command).exchange()
            .expectStatus().isCreated().expectBody(Api.View.class).returnResult().getResponseBody();
        assertEquals(A,view.sha());
        assertEquals("QUEUED",view.status());
        return Long.parseLong(view.id());
    }

    /** 检查补丁只包含当前来源的标记和 A 独有的旧命令。 */
    void verifyPatch(Store store,long id,String expected,String other){
        Job job=Flux.interval(Duration.ofMillis(200)).concatMap(i->store.get(id))
            .filter(Job::settled).next().block(Duration.ofSeconds(40));
        assertEquals("PENDING_REVIEW",job.status(),job.reason());
        assertEquals(A,job.sha());
        String patch=store.diff(id).block();
        assertTrue(patch.contains("clean verify dependency:tree"));
        assertTrue(patch.contains("dependency:tree # "+expected));
        assertFalse(patch.contains("dependency:tree # "+other));
    }

    /** 在真实 API、数据库和容器中验证基准固定与认证失败。 */
    @Test void advance(@LocalServerPort int port,@Autowired Cloud config,@Autowired Store store,
            @Autowired Repositories repos)throws Exception{
        String base="http://127.0.0.1:"+port;
        var web=LoginSession.admin(base).client();
        String head=A;
        Path local=java.nio.file.Files.createDirectories(repos.root.resolve("greeting-demo"));
        try{
            Repositories.git(local,"init","--bare","--template=");
            Repositories.git(local,"-c","protocol.file.allow=always","fetch","--depth=2",
                Path.of("..").toAbsolutePath().normalize().toString(),B);
            Repositories.git(local,"update-ref","refs/heads/main",A);
            push("",A);
            try{
                long hold=enqueue(web,input("greeting-demo","hold"));
                config.occupied.asMono().block(Duration.ofSeconds(15));
                long first=enqueue(web,input("greeting-demo","edit"));
                long second=enqueue(web,input("cloud","edit"));
                assertEquals(hold,store.active().block().id());
                Repositories.git(local,"update-ref","refs/heads/main",B,A);
                push(A,B);
                head=B;
                assertEquals(B,repos.resolve(input("cloud","probe")).block());
                config.deny=true;
                var denied=input("cloud","denied");
                web.post().uri("/api/v1/tasks").bodyValue(denied).exchange().expectStatus().isBadRequest()
                    .expectBody().jsonPath("$.code").isEqualTo("FETCH_FAILED");
                assertTrue(store.replay(denied).blockOptional().isEmpty());
                config.release.tryEmitEmpty();
                verifyPatch(store,first,"greeting-demo","cloud");
                verifyPatch(store,second,"cloud","greeting-demo");
                assertEquals(B,Repositories.git(local,"rev-parse","refs/heads/main").strip());
                config.deny=false;
                assertEquals(B,repos.resolve(input("cloud","probe")).block());
                System.out.println("AC04 hold="+hold+" local="+first+" cloud="+second+" A="+A+" B="+B+" FETCH_FAILED");
            }finally{config.release.tryEmitEmpty();push(head,"");}
        }finally{Runner.cleanup(repos.root).block(Duration.ofSeconds(10));}
    }
}

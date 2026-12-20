/** 显式启用时用公开 GitHub 仓库验证真实只读抓取。 */
package io.devflow;
import io.devflow.domain.Command;
import io.devflow.domain.Job;
import io.devflow.git.Repositories;
import io.devflow.http.Api;
import io.devflow.model.ModelClient;
import io.devflow.scheduler.Runner;
import io.devflow.task.Store;

import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.*;
import reactor.core.publisher.Flux;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="publicGit",matches="true")
@org.springframework.test.annotation.DirtiesContext(classMode=org.springframework.test.annotation.DirtiesContext.ClassMode.AFTER_CLASS)
@SpringBootTest(classes=App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test",
        "devflow.instance=public-test","devflow.home=target/real-git","DEVFLOW_REMOTE=https://github.com/octocat/Hello-World.git",
        "DEVFLOW_BRANCH=master","ZHIPU_API_KEY="})
@Import(PublicGitIT.OnlyModel.class)
class PublicGitIT {
    @org.springframework.boot.test.context.TestConfiguration
    static class OnlyModel {
        /** 仅替换模型，保留正式仓库适配器。 */
        @Bean @Primary ModelClient fixtureModel(){return new FlowIT.Fakes().mockModel();}
    }

    /** 经 HTTP 提交并检查保留的提交、原文件及下载补丁。 */
    @Test void publicReadOnly(@LocalServerPort int port,@Autowired Store store,
                             @Autowired Runner runner,@Autowired Repositories repos)throws Exception{
        try{
            for(int n=0;n<100&&!runner.ready;n++) Thread.sleep(100);
            String base="http://127.0.0.1:"+port;
            var web=LoginSession.admin(base).client();
            var input=new Command(UUID.randomUUID().toString(),"cloud","master","README",
                "add comma","Hello, World!","builtin");
            var response=web.post().uri("/api/v1/tasks").bodyValue(input).exchange()
                .expectStatus().isCreated().expectBody(Api.View.class).returnResult().getResponseBody();
            long id=Long.parseLong(response.id());
            var task=Flux.interval(Duration.ofMillis(150)).concatMap(i->store.get(id))
                .filter(Job::settled).next().block(Duration.ofSeconds(30));
            assertEquals("REMOTE",task.source());
            assertEquals("PENDING_REVIEW",task.status(),task.reason());
            assertEquals(task.sha(),Repositories.git(repos.cache("cloud"),"rev-parse","refs/keep/"+task.sha()).strip());
            assertEquals("Hello World!",Repositories.read(repos.cache("cloud"),task.sha(),"README").strip());
            String patch=web.get().uri("/api/v1/tasks/"+id+"/diff?download=true").exchange()
                .expectStatus().isOk().expectBody(String.class).returnResult().getResponseBody();
            assertTrue(patch.contains("+Hello, World!"));
            System.out.println("Public HTTPS task="+id+" sha="+task.sha()+" status="+task.status());
        }finally{
            Runner.cleanup(repos.root).block(Duration.ofSeconds(10));
        }
    }
}

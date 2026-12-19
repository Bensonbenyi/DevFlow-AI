/** 对已迁移的空库和 I01 副本启动真实服务，验证重启与旧请求兼容性。 */
package io.devflow;

import java.nio.file.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.web.server.context.WebServerApplicationContext;
import org.springframework.test.web.reactive.server.WebTestClient;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named="migrationCheck",matches="true")
class MigrationIT {
    // 自动回归使用临时库，手工验证仍兼容原有两个验收库。
    final String suffix=System.getProperty("migrationSuffix","");
    /** 仅连接指定验收库，关闭模型并使用空工作目录，重放不能依赖远端或缓存。 */
    @Test void restartAndReplay(@TempDir Path home){
        assertTrue(suffix.isEmpty() || suffix.matches("_[a-f0-9]{32}"));
        assertEquals(0,start("i02_empty",home));
        long count=start("i02_copy",home);
        assertTrue(count>0);
        assertEquals(count,start("i02_copy",home));
    }

    /** 每轮独立启动、请求并关闭应用，重放最近一条旧远端任务。 */
    long start(String database,Path home){
        try(var context=new SpringApplicationBuilder(App.class).run("--server.port=0",
                "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/"+database+suffix,
                "--devflow.home="+home,"--ZHIPU_API_KEY=","--DEVFLOW_REMOTE=https://example.invalid/demo.git",
                "--DEVFLOW_BRANCH=main")){
            int port=((WebServerApplicationContext)context).getWebServer().getPort();
            String base="http://127.0.0.1:"+port;
            var web=WebTestClient.bindToServer().baseUrl(base).defaultHeader("Origin",base).build();
            var page=web.get().uri("/api/v1/tasks").exchange().expectStatus().isOk()
                .expectBody(Store.Page.class).returnResult().getResponseBody();
            assertEquals(0,page.running());
            assertEquals(0,page.queued());
            if(database.equals("i02_copy")){
                var store=context.getBean(Store.class);
                var old=store.db.sql("select * from tasks where source='REMOTE' order by id desc limit 1")
                    .map(Store::map).one().block();
                assertNotNull(old);
                assertEquals(old.input().description().codePoints().limit(80).boxed().toList(),
                    old.input().title().codePoints().boxed().toList());
                var body=(tools.jackson.databind.node.ObjectNode)GlmClient.JSON.valueToTree(old.input());
                body.remove("title");
                web.post().uri("/api/v1/tasks").bodyValue(body).exchange().expectStatus().isOk().expectBody()
                    .jsonPath("$.id").isEqualTo(""+old.id()).jsonPath("$.status").isEqualTo(old.status());
                assertFalse(Files.exists(home.resolve("cache")));
                assertEquals(old,store.get(old.id()).block());
                System.out.println("I01 replay #"+old.id()+" total="+page.total());
            }
            return page.total();
        }
    }
}

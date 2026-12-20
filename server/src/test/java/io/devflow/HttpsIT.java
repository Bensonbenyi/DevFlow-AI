/** 启动真实 Netty TLS 服务，验证安全会话无法经明文或异源请求复用。 */
package io.devflow;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.git.Repositories;
import io.devflow.identity.AccessPolicy;
import io.devflow.model.GlmClient;

import java.net.*;
import java.net.http.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.Duration;
import java.util.UUID;
import javax.net.ssl.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.boot.builder.SpringApplicationBuilder;
import static org.junit.jupiter.api.Assertions.*;

class HttpsIT {
    /** 临时证书只受本测试客户端信任，不修改系统信任库。 */
    @Test void secureSession(@TempDir Path home)throws Exception{
        String password=UUID.randomUUID().toString();
        Path file=home.resolve("test.p12");
        var keytool=new ProcessBuilder(Path.of(System.getProperty("java.home"),"bin","keytool").toString(),
            "-genkeypair","-alias","test","-keyalg","EC","-dname","CN=fixture.invalid","-ext","SAN=ip:127.0.0.1,dns:fixture.invalid",
            "-validity","1","-storetype","PKCS12","-keystore",file.toString(),"-storepass:env","TEST_PASSWORD");
        keytool.environment().put("TEST_PASSWORD",password);
        assertEquals(0,keytool.start().waitFor());
        var trust=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        trust.init(KeyStore.getInstance(file.toFile(),password.toCharArray()));
        var tls=SSLContext.getInstance("TLS");
        tls.init(null,trust.getTrustManagers(),null);
        int port;
        try(var socket=new ServerSocket(0,1,InetAddress.getByName("127.0.0.1"))){port=socket.getLocalPort();}
        String origin="https://127.0.0.1:"+port;
        String base=origin+"/api/v1/";
        try(var context=new SpringApplicationBuilder(App.class).profiles("p01").run("--server.port="+port,
            "--DEVFLOW_TLS_STORE="+file.toUri(),"--DEVFLOW_TLS_PASSWORD="+password,"--DEVFLOW_ORIGIN="+origin,
            "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test","--devflow.instance=tls-test",
            "--devflow.home="+home,"--ZHIPU_API_KEY=","--DEVFLOW_REMOTE=");
            var client=HttpClient.newBuilder().sslContext(tls).version(HttpClient.Version.HTTP_1_1).build()){
            // 相同站点未被 Git 信任时必须在 TLS 握手阶段拒绝，禁止回退到明文。
            var repo=new Repositories(home.toString(),origin+"/demo.git","main");
            var command=new Command("reject-cert","cloud","main","Greeting.java","test","check","builtin");
            assertEquals("FETCH_FAILED",assertThrows(Failure.class,()->repo.resolve(command).block()).getMessage());
            var body=HttpResponse.BodyHandlers.ofString();
            // 证书只签发给回环 IP，即使信任该证书，也拒绝名称错误的连接。
            var mismatch=HttpRequest.newBuilder(URI.create(base.replace("127.0.0.1","localhost")+"csrf")).build();
            assertThrows(SSLHandshakeException.class,()->client.send(mismatch,body));
            var csrf=client.send(HttpRequest.newBuilder(URI.create(base+"csrf")).build(),body);
            assertEquals(200,csrf.statusCode());
            String token=GlmClient.JSON.readTree(csrf.body()).get("token").asString();
            var login=HttpRequest.newBuilder(URI.create(base+"login")).header("Content-Type","application/json")
                .header("Cookie",cookie(csrf)).header("X-CSRF-TOKEN",token)
                .POST(HttpRequest.BodyPublishers.ofString(GlmClient.JSON.writeValueAsString(
                    new AccessPolicy.Credentials("admin",System.getenv("DEVFLOW_ADMIN_PASSWORD")))));
            assertEquals(403,client.send(login.setHeader("Origin","http://127.0.0.1:"+port).build(),body).statusCode());
            var session=client.send(login.setHeader("Origin",origin).build(),body);
            assertEquals(200,session.statusCode());
            String valid=cookie(session);
            var me=HttpRequest.newBuilder(URI.create(base+"me")).header("Cookie",valid).timeout(Duration.ofSeconds(4));
            assertEquals(200,client.send(me.build(),body).statusCode());
            var plain=me.uri(URI.create(base.replace("https:","http:")+"me")).header("X-Forwarded-Proto","https").build();
            assertThrows(java.io.IOException.class,()->client.send(plain,body));
        }
    }

    /** 登录前后的会话 Cookie 均须禁止明文传输、脚本读取和跨站使用。 */
    String cookie(HttpResponse<?> response){
        String value=response.headers().firstValue("set-cookie").orElseThrow();
        String flags=value.toLowerCase(java.util.Locale.ROOT);
        assertTrue(flags.contains("secure")&&flags.contains("httponly")&&flags.contains("samesite=strict"));
        return value.split(";")[0];
    }
}

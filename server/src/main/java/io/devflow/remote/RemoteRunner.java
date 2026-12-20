/** 控制面为已领取的任务签发单代租约，远端只接触受控快照和工具动作。 */
package io.devflow.remote;

import io.devflow.domain.*;
import io.devflow.scheduler.*;
import io.devflow.task.Store;
import io.devflow.worker.*;
import java.net.http.HttpClient;
import java.nio.file.*;
import java.security.KeyStore;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import javax.net.ssl.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Lazy;
import org.springframework.http.client.reactive.JdkClientHttpConnector;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;
import reactor.core.publisher.*;
import static io.devflow.remote.Protocol.*;

@Component
@ConditionalOnProperty(name="devflow.nodes.enabled",havingValue="true")
public class RemoteRunner implements ExecutionRunner {
    private final Runner control;
    private final Store store;
    private final List<String> nodes;
    private final AtomicInteger cursor=new AtomicInteger();
    private final WebClient web;

    /** 仅信任运维配置的 HTTPS 站点，节点地址不能由任务或数据库任意指定。 */
    public RemoteRunner(@Lazy Runner control,Store store,@Value("${devflow.nodes.urls}") String urls,
            @Value("${devflow.nodes.token}") String token,@Value("${devflow.nodes.trust}") String trust,
            @Value("${devflow.nodes.password}") String password)throws Exception{
        this.control=control;
        this.store=store;
        nodes=List.of(urls.split(","));
        Failure.require(!nodes.isEmpty()&&nodes.stream().allMatch(n->n.matches("https://[A-Za-z0-9.-]+:[0-9]{1,5}"))
            &&token.matches("[a-zA-Z0-9_-]{32,128}"),"NODE_CONFIG");
        var factory=TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm());
        factory.init(KeyStore.getInstance(Path.of(trust).toFile(),password.toCharArray()));
        var tls=SSLContext.getInstance("TLS");
        tls.init(null,factory.getTrustManagers(),null);
        var http=HttpClient.newBuilder().sslContext(tls).connectTimeout(Duration.ofSeconds(2))
            .version(HttpClient.Version.HTTP_1_1).build();
        web=WebClient.builder().clientConnector(new JdkClientHttpConnector(http))
            .codecs(c->c.defaultCodecs().maxInMemorySize(LIMIT)).defaultHeaders(h->h.setBearerAuth(token)).build();
    }

    /** 同一任务和代次只有一个租约，已取消或失去名额时不得启动。 */
    public Mono<Void> run(Job job){
        return Mono.defer(()->{
            String node=nodes.get(Math.floorMod(cursor.getAndIncrement(),nodes.size()));
            var key=new Key(job.id(),job.attempt(),UUID.randomUUID());
            return store.db.sql("""
                insert into execution_leases(task_id,attempt,node,lease,expires_at)
                select t.id,t.attempt,:node,:lease,clock_timestamp()+interval '12 seconds'
                from tasks t join execution_slots s on s.task_id=t.id and s.attempt=t.attempt
                where t.id=:id and t.attempt=:a and t.status='RUNNING'
                on conflict do nothing
                """).bind("node",node).bind("lease",key.lease()).bind("id",job.id()).bind("a",job.attempt())
                .fetch().rowsUpdated().flatMap(n->n==1?control.execute(job,new RemoteWorkspace(store,this,node,key)):
                    store.active().filter(j->j.id()==job.id()&&j.attempt()==job.attempt()&&"STOPPING".equals(j.status()))
                        .flatMap(control::interrupt));
        });
    }

    /** 重启时回到原节点确认清理，移除仍占用的节点配置不会释放名额。 */
    public Mono<Void> recover(Job job){
        return store.db.sql("select node,lease from execution_leases where task_id=:id and attempt=:a and stopped_at is null")
            .bind("id",job.id()).bind("a",job.attempt()).map(r->new RemoteWorkspace(store,this,r.get(0,String.class),
                new Key(job.id(),job.attempt(),r.get(1,UUID.class)))).one().flatMap(RemoteWorkspace::cleanup);
    }

    /** 校验每份回复的版本、租约、动作与序号，拒绝迟到或串线的结果。 */
    Mono<String> send(String node,Frame frame){
        if(!nodes.contains(node))return Mono.error(new Failure("NODE_REQUIRED"));
        return web.post().uri(node+"/v1/execute").bodyValue(frame).retrieve().bodyToMono(Reply.class)
            .timeout(Duration.ofSeconds(12)).onErrorMap(e->new Failure("INTERRUPTED"))
            .filter(r->r.v()==1&&frame.key().equals(r.key())&&frame.op().equals(r.op())&&r.seq()==frame.seq())
            .switchIfEmpty(Mono.error(new Failure("INTERRUPTED"))).map(r->{
                if(r.error()!=null)throw new Failure(Worker.ERRORS.contains(r.error())?r.error():"INTERRUPTED");
                Failure.require(r.value()!=null,"INTERRUPTED");
                Command.safe(r.value());
                return r.value();
            });
    }
}

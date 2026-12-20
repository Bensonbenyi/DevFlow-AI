/** 回放任务事件并实时复核授权。 */
package io.devflow.http;
import io.devflow.domain.Event;
import io.devflow.domain.Failure;
import io.devflow.identity.AccessPolicy;
import io.devflow.task.Store;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.http.*;
import org.springframework.http.codec.ServerSentEvent;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.*;

@RestController
@RequestMapping("/api/v1")
public class EventStream {
    public final Store store;
    public final AtomicInteger subscribers=new AtomicInteger();
    @org.springframework.beans.factory.annotation.Autowired(required=false)
    private org.springframework.session.ReactiveSessionRepository<?> sessions;

    /** 长连接持有的 WebSession 是本地快照，逐批重读共享会话以识别异地退出和过期。 */
    private Mono<Boolean> allowed(org.springframework.web.server.WebSession session,io.devflow.domain.Actor actor,String repo){
        return Mono.defer(()->{
            if(session.isExpired()||!actor.equals(session.getAttribute(AccessPolicy.KEY)))return Mono.just(false);
            Mono<Boolean> live=sessions==null?Mono.just(true):sessions.findById(session.getId())
                .map(s->actor.equals(s.getAttribute(AccessPolicy.KEY))).defaultIfEmpty(false);
            return live.filter(Boolean::booleanValue).flatMap(ok->AccessPolicy.valid(store,actor))
                .filter(Boolean::booleanValue).flatMap(ok->AccessPolicy.permitted(store,actor,repo))
                .defaultIfEmpty(false).onErrorReturn(false);
        });
    }
    /** 注入共享事务所用的数据访问服务。 */
    public EventStream(Store store){this.store=store;}
    /** 授权完成后才开始回放，停用账号主动结束已打开的连接。 */
    @GetMapping(value="/tasks/{id}/events",produces=MediaType.TEXT_EVENT_STREAM_VALUE)
    public Flux<ServerSentEvent<Event>> stream(@PathVariable long id,org.springframework.web.server.WebSession session,
            @RequestHeader(value="Last-Event-ID",defaultValue="0") long cursor){
        return AccessPolicy.authorized(store,id).flatMapMany(job->AccessPolicy.current()
            .flatMapMany(a->events(id,cursor,allowed(session,a,job.input().repoId())))
                .doOnSubscribe(s->subscribers.incrementAndGet()).doFinally(signal->subscribers.decrementAndGet()));
    }

    /** 按游标分批发送已提交事件，空闲发送心跳，读到终态后关闭。 */
    public Flux<ServerSentEvent<Event>> events(long id,long cursor){
        return events(id,cursor,Mono.just(true));
    }

    /** 对每批即将发送的事件复查权限，撤权后不再发送缓存内容。 */
    public Flux<ServerSentEvent<Event>> events(long id,long cursor,Mono<Boolean> permission){
        Failure.require(cursor>=0,"INVALID_CURSOR");
        return store.get(id).flatMapMany(initial->{
            AtomicLong position=new AtomicLong(cursor),last=new AtomicLong(System.nanoTime());
            AtomicBoolean closed=new AtomicBoolean();
            return Flux.defer(()->store.events(id,position.get()).collectList().flatMapMany(batch->permission.flatMapMany(ok->{
                if(!ok){
                    closed.set(true);
                    return Flux.empty();
                }
                if(!batch.isEmpty()){
                    last.set(System.nanoTime());
                    return Flux.fromIterable(batch).map(e->{
                        position.set(e.seq());
                        return ServerSentEvent.builder(e).event(e.type()).id(""+e.seq()).build();
                    });
                }
                return store.get(id).flatMapMany(j->{
                    if(j.settled() && position.get()>=j.seq()){
                        closed.set(true);
                        return Flux.just(ServerSentEvent.<Event>builder().event("end")
                            .data(new Event(""+id,j.seq(),j.attempt(),1,"end",j.status(),Instant.now(),null)).build());
                    }
                    if(System.nanoTime()-last.get()>=15000000000L){
                        last.set(System.nanoTime());
                        return Flux.just(ServerSentEvent.<Event>builder().comment("heartbeat").build());
                    }
                    return Mono.delay(Duration.ofMillis(500)).thenMany(Flux.<ServerSentEvent<Event>>empty());
                });
            }))).repeat(()->!closed.get());
        });
    }
}

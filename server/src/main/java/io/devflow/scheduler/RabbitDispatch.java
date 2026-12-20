/** AMQP 1.0 只唤醒队首，实际领取由 PostgreSQL 事务决定。 */
package io.devflow.scheduler;

import io.devflow.domain.Job;
import io.devflow.task.Store;
import org.apache.qpid.protonj2.client.*;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import java.util.concurrent.TimeUnit;

@Component
@ConditionalOnProperty(name="devflow.rabbit.enabled",havingValue="true")
public final class RabbitDispatch {
    private static final String ADDRESS="/queues/devflow.tasks";
    private final Store store;
    private final String host;
    private final int port;
    private final ConnectionOptions options;
    private final Client client=Client.create();
    private final reactor.core.scheduler.Scheduler io=Schedulers.newBoundedElastic(1,8,"amqp");
    private Connection connection;
    private Sender sender;
    private Receiver receiver;

    /** 使用独立账号、有限等待时间，跨主机只允许 TLS。 */
    public RabbitDispatch(Store store,@Value("${devflow.rabbit.host:127.0.0.1}") String host,
            @Value("${devflow.rabbit.port:55672}") int port,@Value("${devflow.rabbit.user:devflow}") String user,
            @Value("${devflow.rabbit.password}") String password,@Value("${devflow.rabbit.tls:false}") boolean tls){
        if(password.isBlank()||(!tls&&!host.equals("127.0.0.1")))throw new IllegalArgumentException("AMQP_CONFIG");
        this.store=store;
        this.host=host;
        this.port=port;
        options=new ConnectionOptions().user(user).password(password).virtualHost("vhost:/").sslEnabled(tls)
            .openTimeout(2000).sendTimeout(2000).requestTimeout(2000).closeTimeout(1000);
    }

    /** 断线重建两条链路，禁用自动确认且一次只预取一条。 */
    private void connect()throws Exception{
        if(connection!=null)return;
        connection=client.connect(host,port,options);
        sender=connection.openSender(ADDRESS);
        receiver=connection.openReceiver(ADDRESS,new ReceiverOptions().autoAccept(false).creditWindow(1));
    }

    /** 连接失败或领取事务失败时关闭链路，让未确认消息重新投递。 */
    void reset(){
        if(connection!=null)connection.close();
        connection=null;
    }

    /** 停机时归还未确认的消息并释放客户端线程。 */
    @jakarta.annotation.PreDestroy
    public void close(){io.dispose();reset();client.close();}

    /** 只有收到代理的持久化接收确认才记录发送时间。 */
    Mono<Void> publish(String key){
        return Mono.<Void>fromRunnable(()->{
            try{
                connect();
                sender.send(Message.create(key).durable(true)).awaitAccepted(2,TimeUnit.SECONDS);
            }catch(Exception e){reset();throw new IllegalStateException("AMQP_SEND",e);}
        }).subscribeOn(io);
    }

    /** 对已发未领的队首每秒补发，恢复旧应用回退窗口内缺少出站记录的任务。 */
    private Mono<Void> notifyHead(){
        return store.db.sql("""
            with head as (select id,attempt+1 as next from tasks where status='QUEUED' order by queued_at,id limit 1)
            select h.id,h.next from head h left join dispatch_outbox d on d.task_id=h.id
            where d.sent_at is null or d.sent_at<clock_timestamp()-interval '1 second'
            """).map(r->new Notice(r.get(0,Long.class),r.get(1,Integer.class))).one()
            .flatMap(n->publish(n.id()+"-"+n.attempt()).then(store.db.sql("""
                insert into dispatch_outbox(task_id,attempt,sent_at) values(:id,:a,clock_timestamp())
                on conflict(task_id) do update set sent_at=excluded.sent_at
                """).bind("id",n.id()).bind("a",n.attempt()).then()));
    }
    private record Notice(long id,int attempt){}

    /** 阻塞收发只在专用线程执行，错误或重复通知不允许绕过队首校验。 */
    Mono<Delivery> receive(){
        return Mono.fromCallable(()->{
            try{connect();return receiver.receive(100,TimeUnit.MILLISECONDS);}
            catch(Exception e){reset();throw e;}
        }).subscribeOn(io);
    }

    /** 事务完成后才确认，即使确认回执丢失也必须执行已经提交的任务。 */
    public Mono<Job> claim(){
        return notifyHead().then(receive()).flatMap(delivery->Mono.fromCallable(()->{
            Object body=delivery.message().body();
            if(!(body instanceof String key)||!key.matches("[1-9][0-9]{0,17}-[1-9][0-9]{0,8}"))return new Notice(-1,-1);
            String[] parts=key.split("-");
            return new Notice(Long.parseLong(parts[0]),Integer.parseInt(parts[1]));
        }).subscribeOn(io).flatMap(n->n.id()<0?Mono.<Job>empty():store.claim(n.id(),n.attempt()))
            .singleOptional().flatMap(result->Mono.fromRunnable(()->{
                try{delivery.accept();}catch(Exception e){reset();}
            }).subscribeOn(io).then(Mono.justOrEmpty(result)))
            .onErrorResume(error->Mono.fromRunnable(this::reset).subscribeOn(io).then(Mono.error(error))));
    }
}

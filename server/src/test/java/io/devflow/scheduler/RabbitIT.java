/** 用隔离队列验证发布中断、未确认退出、重复投递和旧代次。 */
package io.devflow.scheduler;

import io.devflow.App;
import io.devflow.domain.*;
import io.devflow.task.Store;
import java.util.*;
import org.junit.jupiter.api.*;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfEnvironmentVariable(named="DEVFLOW_RABBIT_ENABLED",matches="true")
@SpringBootTest(classes=App.class,webEnvironment=SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties={"spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test","devflow.scheduler-id=manual"})
class RabbitIT {
    @Autowired Store store;
    @Autowired RabbitDispatch broker;

    /** 只写数据库，模拟应用在发送前退出。 */
    private long enqueue(){
        var c=new Command(UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","outbox","check","builtin");
        return store.create(c.validate(),"LOCAL","a".repeat(40)).block().job().id();
    }

    /** 错序与旧消息不能跳过队首，被中断的消费必须可以再次领取。 */
    @Test void recover(){
        long canceled=enqueue(),first=enqueue(),last=enqueue();
        try{
            store.cancel(canceled).block();
            assertNull(store.claim(last,1).block());
            assertNull(store.claim(first,2).block());
            assertNull(store.claim(canceled,1).block());
            broker.publish(canceled+"-1").block();
            broker.publish(first+"-1").block();
            assertNotNull(broker.receive().block());
            broker.reset();
            for(long id:List.of(first,last)){
                Job job=null;
                for(int i=0;i<25&&job==null;i++)job=broker.claim().block();
                assertNotNull(job);
                assertEquals(id,job.id());
                assertNull(store.claim(id,1).block());
                assertNull(store.claim(last,1).block());
                store.settle(job,null,"INTERRUPTED").block();
            }
            assertEquals("CANCELED",store.get(canceled).block().status());
            assertNotNull(store.db.sql("select sent_at from dispatch_outbox where task_id=:id")
                .bind("id",last).map(r->r.get(0)).one().block());
        }finally{
            for(long id:List.of(canceled,first,last)){
                Job job=store.get(id).block();
                if(job.status().equals("QUEUED"))store.cancel(id).block();
                if(job.status().equals("RUNNING"))store.settle(job,null,"INTERRUPTED").block();
            }
        }
    }
}

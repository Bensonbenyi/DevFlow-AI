/** 用可计数的模型替身证明每次调用前都核对额度、并发和时限。 */
package io.devflow.agent;
import io.devflow.domain.Action;
import io.devflow.domain.ModelCall;
import io.devflow.model.Session;
import io.devflow.worker.Worker;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import static org.junit.jupiter.api.Assertions.*;

class BudgetTest {
    /** 重试未匹配动作也消耗同一笔额度，缺失用量明确返回未知。 */
    @Test void limits(){
        for(String reason:List.of("TOKEN_LIMIT","STEP_LIMIT","USAGE_UNKNOWN")){
            var calls=new AtomicInteger();
            var history=new ArrayList<ModelCall>();
            Session fake=reply->{
                calls.incrementAndGet();
                return Mono.just(new Action("read_file",Worker.JSON.createObjectNode(),null,
                    reason.equals("USAGE_UNKNOWN")?null:4));
            };
            var agent=new BuiltinAgentAdapter(c->fake);
            if(reason.equals("TOKEN_LIMIT"))agent.tokenLimit=8;
            if(reason.equals("STEP_LIMIT"))agent.callLimit=2;
            StepVerifier.create(agent.round(fake,a->"NO_MATCH",event->{
                history.add(event);
                return Mono.empty();
            },1,"")).expectErrorMessage(reason).verify();
            assertEquals(reason.equals("USAGE_UNKNOWN")?1:2,calls.get());
            assertEquals(calls.get()*2,history.size());
            if(reason.equals("USAGE_UNKNOWN"))assertNull(history.getLast().totalTokens());
        }
    }

    /** 已到期的任务和并发调用不能触达模型，取消后释放名额。 */
    @Test void admission(){
        var calls=new AtomicInteger();
        Session blocked=response->{calls.incrementAndGet();return Mono.never();};
        var agent=new BuiltinAgentAdapter(c->blocked);
        agent.timeout=0;
        StepVerifier.create(agent.round(blocked,null,e->Mono.empty(),1,"")).expectErrorMessage("TIMEOUT").verify();
        assertEquals(0,calls.get());
        agent.timeout=300;
        var first=agent.round(blocked,null,e->Mono.empty(),1,"").subscribe();
        StepVerifier.create(agent.round(blocked,null,e->Mono.empty(),1,"")).expectErrorMessage("MODEL_BUSY").verify();
        first.dispose();
        assertFalse(agent.calling.get());
        assertEquals(1,calls.get());
    }
}

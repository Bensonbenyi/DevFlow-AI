/** 用可控替身验证一次性复核的会话隔离、预算、拒绝与取消。 */
package io.devflow.agent;

import io.devflow.domain.*;
import io.devflow.model.*;
import io.devflow.worker.*;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Mono;
import reactor.test.StepVerifier;
import static org.junit.jupiter.api.Assertions.*;

class SubAgentTest {
    final AtomicInteger parent=new AtomicInteger(),child=new AtomicInteger(),writes=new AtomicInteger();
    final List<ModelCall> history=new java.util.concurrent.CopyOnWriteArrayList<>();
    final Command input=new Command("test","r","main","f","private parent request","criteria","builtin");
    final Job job=new Job(1,1,input,"LOCAL","sha","RUNNING","EDIT",1,1,Instant.now(),Instant.now(),null,null,null);
    final ToolSession workspace=new ToolSession(){
        /** 仅主会话能触达这个入口。 */
        public String act(Action a){writes.incrementAndGet();return "DONE";}
        /** 不暴露任务、历史或工作区。 */
        public String preview(){return "diff --git a/f b/f";}
    };

    /** 复核和编辑分别统计，确认没有向子会话传父会话上下文。 */
    BuiltinAgentAdapter create(Mono<Action> result){
        var agent=new BuiltinAgentAdapter(new ModelClient(){
            /** 原会话只能收到经过校验的简短意见。 */
            public Session open(Command command){
                return reply->{
                    if(parent.incrementAndGet()>1)assertTrue(reply.contains("遗漏边界"));
                    return Mono.just(new Action("finish",Worker.JSON.createObjectNode().put("summary","done"),"glm-test",2));
                };
            }
            /** 拒绝第二次派生，输入只能是两个白名单字段。 */
            public Session review(String criteria,String patch){
                assertEquals(1,child.incrementAndGet());
                assertEquals("criteria",criteria);
                assertEquals("diff --git a/f b/f",patch);
                return reply->{assertEquals("",reply);return result;};
            }
        });
        agent.subAgent=true;
        return agent;
    }

    /** 保留实际回传给调度器的脱敏事件。 */
    Mono<AgentResult> run(BuiltinAgentAdapter agent){
        return agent.run(job,workspace,event->{history.add(event);return Mono.empty();});
    }

    /** 报告一次遗漏后只允许父会话完成文件动作。 */
    @Test void once(){
        var agent=create(Mono.just(new Action("report",Worker.JSON.createObjectNode()
            .put("status","FINDINGS").put("note","遗漏边界"),"glm-test",5)));
        run(agent).block();
        assertEquals(2,parent.get());
        assertEquals(1,writes.get());
        assertEquals(1,child.get());
        assertEquals(6,history.size());
        assertEquals("sub_review",history.get(3).tool());
        assertFalse(history.toString().contains("遗漏边界"));
    }

    /** 子会话请求写入、再次派生或伪造结论都拒绝。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(strings={"replace_text","spawn","finish","report"})
    void reject(String tool){
        var agent=create(Mono.just(new Action(tool,Worker.JSON.createObjectNode(),"glm-test",4)));
        StepVerifier.create(run(agent)).expectErrorMessage("TOOL_DENIED").verify();
        assertEquals(0,writes.get());
        assertFalse(agent.calling.get());
    }

    /** 两种复核流程必须互斥，禁用后不提供可选角色。 */
    @Test void exclusive(){
        var agent=create(Mono.never());
        assertThrows(IllegalArgumentException.class,()->new ReviewFlow(null,agent,null,true));
        assertTrue(new ReviewFlow(null,agent,null,false).choices().isEmpty());
    }

    /** 子调用报告的用量超过剩余预算时不能继续父会话。 */
    @Test void tokenBudget(){
        var agent=create(Mono.just(new Action("report",Worker.JSON.createObjectNode()
            .put("status","FINDINGS").put("note","遗漏边界"),"glm-test",5)));
        agent.tokenLimit=6;
        StepVerifier.create(run(agent)).expectErrorMessage("TOKEN_LIMIT").verify();
        assertEquals(1,parent.get());
        assertEquals(1,child.get());
        assertEquals(0,writes.get());
    }

    /** 预算已用尽时不能发起子请求。 */
    @Test void limited(){
        var agent=create(Mono.never());
        agent.callLimit=1;
        StepVerifier.create(run(agent)).expectErrorMessage("STEP_LIMIT").verify();
        assertEquals(0,child.get());
    }

    /** 子请求超时或被父任务取消时立即释放名额并终止底层订阅。 */
    @org.junit.jupiter.params.ParameterizedTest
    @org.junit.jupiter.params.provider.ValueSource(booleans={true,false})
    void stop(boolean cancel)throws Exception{
        var started=new java.util.concurrent.CountDownLatch(1);
        var aborted=new AtomicBoolean();
        var agent=create(Mono.<Action>never().doOnSubscribe(s->started.countDown()).doOnCancel(()->aborted.set(true)));
        agent.timeout=2;
        var future=run(agent).toFuture();
        assertTrue(started.await(1,java.util.concurrent.TimeUnit.SECONDS));
        if(cancel)future.cancel(true);
        else assertEquals("TIMEOUT",assertThrows(java.util.concurrent.CompletionException.class,future::join).getCause().getMessage());
        assertTrue(aborted.get());
        assertFalse(agent.calling.get());
        assertEquals(0,writes.get());
    }
}

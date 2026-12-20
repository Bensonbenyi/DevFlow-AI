/** 固定实现、只读审查、人工验收的顺序，只有实现者能产生补丁。 */
package io.devflow.agent;

import io.devflow.domain.*;
import io.devflow.model.GlmClient;
import io.devflow.task.Store;
import io.devflow.worker.ContainerSession;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.AtomicReference;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

@Component
public class ReviewFlow {
    private final Store store;
    private final BuiltinAgentAdapter builtin;
    private final CodexAdapter codex;
    public boolean enabled;

    /** 两种编排不能同时启动，独立审查也必须逐任务手动选择。 */
    public ReviewFlow(Store store,BuiltinAgentAdapter builtin,CodexAdapter codex,@Value("${devflow.multi-agent:false}") boolean enabled){
        if(enabled&&builtin.subAgent)throw new IllegalArgumentException("REVIEW_MODE_CONFLICT");
        this.store=store;this.builtin=builtin;this.codex=codex;this.enabled=enabled;
    }

    /** 只提供当前真正能够调用的审查者。 */
    public List<String> choices(){
        if(!enabled||builtin.subAgent)return List.of();
        List<String> available=new ArrayList<>();
        if(builtin.model.ready())available.add("builtin");
        if(codex.enabled())available.add("codex");
        return List.copyOf(available);
    }

    /** 版本只来自已配置适配器，避免模型文本冒充执行身份。 */
    private static String version(String agent){
        return "codex".equals(agent)?"Codex CLI 0.179.0 / gpt-5.4-mini":"内置 1.0.0 / "+GlmClient.MODEL;
    }

    /** 从已提交的实现者调用逐轮恢复总额度，任一用量未知都禁止再调用。 */
    private Mono<ReviewReport.Usage> implementation(Job job){
        return store.db.sql("""
            select coalesce(max(call_step),0) as steps,
              case when count(*)=count(total_tokens) then sum(total_tokens) end as tokens
            from task_events where task_id=:id and attempt=:a and call_outcome<>'STARTED'
            """).bind("id",job.id()).bind("a",job.attempt())
            .map(row->new ReviewReport.Usage(version(job.input().agent()),
                Duration.between(job.startedAt(),Instant.now()).toMillis(),row.get("steps",Integer.class),
                row.get("tokens",Long.class))).one();
    }

    /** 摘要固定后才允许回收实现者，再用同一名额开启独立会话。 */
    public Mono<ReviewReport> run(Job job,String patch,Mono<Void> release,ContainerSession isolated){
        return Mono.defer(()->{
            String reader=job.input().reviewAgent();
            if(!choices().contains(reader))return Mono.error(new Failure("AGENT_DISABLED"));
            Failure.require(patch.equals(store.redact(patch)),"DIFF_BLOCKED");
            return Mono.fromCallable(()->HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(patch.getBytes(StandardCharsets.UTF_8)))).flatMap(digest->
                release.then(implementation(job)).flatMap(usage->store.event(job,"phase",
                    "REVIEW "+version(job.input().agent())+" → "+version(reader)+" patch="+digest)
                    .then(Mono.defer(()->inspect(job,patch,digest,usage,isolated)))));
        });
    }

    /** 审查异常原样标记为失败类型，不自动通过或修改实现者冻结的内容。 */
    private Mono<ReviewReport> inspect(Job job,String patch,String digest,ReviewReport.Usage author,ContainerSession isolated){
        String reader=job.input().reviewAgent();
        AgentAdapter adapter="codex".equals(reader)?codex:builtin;
        var budget=builtin.new Budget(job.startedAt());
        budget.lastStep=author.calls();
        budget.unknown=author.tokens()==null||author.calls()==0;
        budget.known=budget.unknown?0:author.tokens();
        long start=System.nanoTime();
        var recorded=new AtomicReference<ModelCall>();
        return Mono.defer(()->builtin.inspect(patch,budget,call->{
            recorded.set(call);
            return store.event(job,"log",call.summary(),call);
        },"independent_review",ignored->adapter.review(job.input().acceptanceCriteria(),patch,isolated)))
            .onErrorResume(Failure.class,error->Mono.just(new Finding(switch(error.getMessage()){
                case "TIMEOUT","STEP_LIMIT","TOKEN_LIMIT","USAGE_UNKNOWN","TOOL_DENIED" -> error.getMessage();
                default -> "REVIEW_FAILED";
            },"审查未完成，请人工核对补丁。")))
            .flatMap(result->{
                var call=recorded.get();
                var review=new ReviewReport.Usage(version(reader),(System.nanoTime()-start)/1000000,
                    call==null?0:1,call==null||call.totalTokens()==null?null:call.totalTokens().longValue());
                var report=new ReviewReport(digest,result.status(),store.redact(result.note()),author,review);
                return store.event(job,"phase","REVIEW_RESULT / "+result.status()).thenReturn(report);
            });
    }
}

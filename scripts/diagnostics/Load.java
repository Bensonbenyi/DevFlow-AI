/** 云端压测只使用测试库和固定输入，不调用付费模型。 */
package io.devflow;
import io.devflow.domain.*;
import io.devflow.task.Store;
import io.devflow.git.Repositories;
import io.devflow.worker.ContainerSession;
import io.devflow.scheduler.Runner;
import java.util.Arrays;
import org.springframework.boot.SpringApplication;
import org.springframework.context.annotation.*;
import org.springframework.web.bind.annotation.*;
import reactor.core.publisher.Mono;
@RestController
public class Load {
    static volatile boolean begin;
    /** 由已授权测试脚本通知日志开始，正式发布包不包含此接口。 */
    @PostMapping("/api/v1/admin/start-test") long start(){begin=true;return System.currentTimeMillis();}
    /** 核对客户端与服务器时间差。 */
    @GetMapping("/api/v1/admin/clock") long now(){return System.currentTimeMillis();}
    /** 暂停自动领取，测试驱动手动占位。 */
    @Bean @Primary Store manual(org.springframework.r2dbc.core.DatabaseClient db,org.springframework.transaction.reactive.TransactionalOperator tx){
        return new Store(db,tx){
            /** 禁止后台轮询与本次演练争抢。 */
            @Override public Mono<Job> claim(){return Mono.empty();}
        };
    }
    /** 单个任务持有容器期间持续三分钟写入 180 条编号日志。 */
    public static void main(String[] args)throws Exception{
        // 明确传入专用测试地址和实例标识，拒绝误用生产默认库。
        var flags=Arrays.asList(args);
        if(!flags.contains("--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/devflow_test") ||
           !flags.contains("--devflow.instance=p02") || !flags.contains("--server.port=18443") ||
           !flags.contains("--server.address=127.0.0.1") || !flags.contains("--spring.profiles.active=p01"))
            throw new IllegalArgumentException("仅支持回环测试实例");
        try(var ctx=SpringApplication.run(App.class,args)){
            var store=ctx.getBean(Store.class);
            var runner=ctx.getBean(Runner.class);
            while(!runner.ready)Thread.sleep(100);
            var state=store.list(1,1).block();
            if(state.queued()!=0 || state.running()!=0)throw new IllegalStateException("请先排空测试库");
            var c=new Command(java.util.UUID.randomUUID().toString(),"greeting-demo","main","Greeting.java","load","verify","builtin").validate();
            var sha=ctx.getBean(Repositories.class).resolve(c).block();
            var expected=store.create(c,"LOCAL",sha).block().job();
            var j=new Store(store.db,store.tx).claim().block();
            if(j==null||j.id()!=expected.id())throw new IllegalStateException("测试库存在其他提交");
            var worker=new ContainerSession(runner.runtime,j.id(),j.attempt());
            try{
                worker.prepare("Greeting.java","class Greeting {}");
                System.out.println("LOAD_READY="+j.id());
                for(int i=0;!begin&&i<1200;i++)Thread.sleep(100);
                if(!begin)throw new IllegalStateException();
                long start=System.nanoTime();
                for(int n=1;n<=180;n++){
                    store.event(j,"log","sample-"+n+"-"+System.currentTimeMillis()).block();
                    Thread.sleep(Math.max(0,n*1000L-(System.nanoTime()-start)/1000000));
                }
                // 兼容尚未提供 memory.peak 的内核，读取工作进程的常驻内存高水位。
                System.out.println(ContainerSession.docker("exec",worker.name,"grep","VmHWM","/proc/1/status"));
            }finally{
                worker.cleanup().block();
                store.settle(j,null,"INTERRUPTED").block();
                Thread.sleep(8000);
            }
        }
    }
}

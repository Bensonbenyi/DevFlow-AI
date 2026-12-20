/** 控制面持有 Docker 生命周期，管道与清理分开调度以便超时后中断阻塞读取。 */
package io.devflow.worker;
import io.devflow.domain.Action;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;

import java.io.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;
import reactor.util.retry.Retry;

public final class ContainerSession implements ExecutionWorkspace {
    private static final org.slf4j.Logger LOG=org.slf4j.LoggerFactory.getLogger(ContainerSession.class);
    private static final reactor.core.scheduler.Scheduler CLEANER=Schedulers.newBoundedElastic(1,8,"docker-clean");
    public final String name;
    public final long id;
    public final int attempt;
    private final WorkerRuntime runtime;
    private Process process;
    private Worker.Channel channel;
    private boolean closed;

    /** 使用稳定实例标识，以便重启后定位同一代的遗留容器。 */
    public ContainerSession(WorkerRuntime runtime,long id,int attempt){
        this.runtime=runtime;
        this.id=id;
        this.attempt=attempt;
        name="devflow-"+runtime.instance+"-"+id+"-"+attempt;
    }

    /** Docker 客户端只继承定位程序及连接引擎所需的环境。 */
    public static Process launch(String... args)throws IOException{
        var command=new ArrayList<>(List.of("docker"));
        command.addAll(List.of(args));
        var pb=new ProcessBuilder(command).redirectError(ProcessBuilder.Redirect.DISCARD);
        pb.environment().keySet().removeIf(k->!Set.of("PATH","SYSTEMROOT","WINDIR","TEMP","TMP","HOME",
            "USERPROFILE","APPDATA","LOCALAPPDATA","DOCKER_CONFIG","DOCKER_HOST","DOCKER_CONTEXT",
            "DOCKER_TLS_VERIFY","DOCKER_CERT_PATH").contains(k.toUpperCase(Locale.ROOT)));
        return pb.start();
    }

    /** 并发排空输出，最多保留 1 MiB，超限或非正常退出均不能作为清理凭据。 */
    public static String docker(String... args)throws Exception{
        Process p=launch(args);
        int limit=1024*1024;
        var output=new FutureTask<byte[]>(()->{
            try(var in=p.getInputStream()){
                byte[] data=in.readNBytes(limit+1);
                if(data.length>limit)in.transferTo(OutputStream.nullOutputStream());
                return data;
            }
        });
        try{
            Thread.startVirtualThread(output);
            p.getOutputStream().close();
            if(!p.waitFor(25,TimeUnit.SECONDS)||p.exitValue()!=0)throw new IOException();
            byte[] bytes=output.get(2,TimeUnit.SECONDS);
            if(bytes.length>limit)throw new IOException("DOCKER_OUTPUT_LIMIT");
            return new String(bytes,java.nio.charset.StandardCharsets.UTF_8).strip();
        }finally{
            if(p.isAlive())p.destroyForcibly().waitFor();
            output.cancel(true);
        }
    }

    /** 创建和关闭互斥，避免取消后迟到的创建操作留下容器。 */
    private synchronized Worker.Channel start(String image)throws Exception{
        if(closed||Thread.currentThread().isInterrupted())throw new InterruptedException();
        String cid=docker("create","--pull=never","-i","--name",name,"--network=none",
            "--cpus=1","--memory=512m","--memory-swap=512m","--pids-limit=128",
            "--user=101:101","--cap-drop=ALL","--security-opt=no-new-privileges","--read-only",
            "--tmpfs=/tmp:rw,nosuid,nodev,noexec,size=32m,mode=1777","--log-driver=none",
            "--label=devflow.instance="+runtime.instance,"--label=devflow.task="+id,"--label=devflow.attempt="+attempt,
            image,Long.toString(id),Integer.toString(attempt));
        if(!cid.matches("[0-9a-f]{64}"))throw new IOException();
        process=launch("start","-ai",cid);
        channel=new Worker.Channel(id,attempt,new BufferedInputStream(process.getInputStream()),process.getOutputStream());
        return channel;
    }

    /** 外部进程只收到授权快照，正常退出且回收后才允许重建文件工具。 */
    public String external(String image,Exchange exchange)throws Exception{
        var pipe=start(image);
        String content=exchange.run(pipe.in(),pipe.out());
        pipe.out().close();
        Failure.require(process.waitFor(10,TimeUnit.SECONDS)&&process.exitValue()==0&&
            "false".equals(docker("inspect","--format","{{.State.OOMKilled}}",name)),"CLI_FAILED");
        synchronized(this){
            if(closed)throw new InterruptedException();
            discard();
        }
        return content;
    }

    /** 限定外部协议只能访问当前进程的输入输出。 */
    public interface Exchange {
        /** 读取有界事件并返回最终文本。 */
        String run(InputStream in,OutputStream out)throws Exception;
    }

    /** 只传已固定提交中的授权文件。 */
    public void prepare(String file,String original)throws Exception{
        prepare(Map.of(file,original),false);
    }

    /** 每帧只传一个已校验文件，全部就绪后才能发起动作。 */
    public void prepare(Map<String,String> files,boolean directory)throws Exception{
        prepare(files,directory,"edit");
    }

    /** 在首帧固定执行阶段。 */
    private void prepare(Map<String,String> files,boolean directory,String mode)throws Exception{
        Failure.require("OK".equals(start(runtime.imageId).request("prepare",Map.of("directory",directory,"count",files.size(),"mode",mode))),"PREPARE_FAILED");
        for(var entry:files.entrySet())
            Failure.require("OK".equals(channel.request("file",Map.of("file",entry.getKey(),"text",entry.getValue()))),"PREPARE_FAILED");
    }

    /** 必须先确认上一容器消失，取消后禁止再创建下一个容器。 */
    public String next(Map<String,String> files,String patch,boolean verify)throws Exception{
        synchronized(this){
            if(closed)throw new InterruptedException();
            discard();
        }
        prepare(files,false,verify?"verify":"repair");
        String response=channel.request("patch",Base64.getEncoder().encodeToString(patch.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        if(!verify)return response;
        process.getOutputStream().close();
        if(!process.waitFor(10,TimeUnit.SECONDS)||process.exitValue()!=0||channel.in().read()!=-1||
                !"false".equals(docker("inspect","--format","{{.State.OOMKilled}}",name)))
            throw new Failure("VERIFICATION_FAILED");
        Failure.require(Set.of("PASS","CHECK_FAILED","COMPILE_FAILED").contains(response),"VERIFICATION_FAILED");
        return response;
    }

    /** 不转发模型标识、用量、任务描述或会话。 */
    public String act(Action action)throws Exception{
        return channel.request("action",Map.of("name",action.name(),"args",action.args()));
    }

    /** 候选预览不冻结工作树，只供一次只读复核。 */
    public String preview()throws Exception{return channel.request("preview","");}

    /** 仅接受正常退出且没有多余帧的最终补丁。 */
    public String collect()throws Exception{
        channel.send("collect","");
        var encoded=new StringBuilder();
        while(true){
            var frame=channel.receive();
            String type=frame.get("type").asString(),part=frame.get("payload").asString();
            if(type.equals("error")&&Worker.ERRORS.contains(part))throw new Failure(part);
            Failure.require(type.equals("collect")&&frame.get("payload").isString(),"ARTIFACT_FAILED");
            if(part.isEmpty())break;
            Failure.require(encoded.length()+part.length()<=1398104,"DIFF_BLOCKED");
            encoded.append(part);
        }
        byte[] bytes=Base64.getDecoder().decode(encoded.toString());
        Failure.require(bytes.length<=1048576,"DIFF_BLOCKED");
        String patch=java.nio.charset.StandardCharsets.UTF_8.newDecoder().decode(java.nio.ByteBuffer.wrap(bytes)).toString();
        Command.safe(patch);
        process.getOutputStream().close();
        if(!process.waitFor(10,TimeUnit.SECONDS)||process.exitValue()!=0)throw new Failure("AGENT_FAILED");
        if(channel.in().read()!=-1)
            throw new Failure("ARTIFACT_FAILED");
        Failure.require(!patch.isBlank(),"NO_CHANGES");
        return patch;
    }

    /** 用名称和全部标签过滤，禁止误删其他部署或代次。 */
    private String owned()throws Exception{
        return docker("ps","-aq","--no-trunc","--filter=name=^/"+name+"$",
            "--filter=label=devflow.instance="+runtime.instance,"--filter=label=devflow.task="+id,
            "--filter=label=devflow.attempt="+attempt);
    }

    /** 在独立线程回收，只有引擎确认无残留后才能结算释放名额。 */
    public synchronized void remove()throws Exception{
        closed=true;
        discard();
    }

    /** 切换阶段与最终回收复用同一套归属核对。 */
    private void discard()throws Exception{
        if(process!=null&&process.isAlive())process.destroyForcibly().waitFor();
        String cid=owned();
        if(!cid.isEmpty()){
            if(!cid.matches("[0-9a-f]{64}"))throw new IOException();
            // 暂停中的容器可能拒绝 stop，仍按已核对的完整容器 ID 强制回收。
            try{docker("stop","--time=10",cid);}
            catch(IOException ignored){if(!cid.equals(owned()))throw ignored;}
            docker("rm","-f","-v",cid);
            if(!owned().isEmpty())throw new IOException();
        }
    }

    /** 引擎断开时保持占位，恢复后继续确认。 */
    public Mono<Void> cleanup(){
        return Mono.<Void>fromCallable(()->{remove();return null;}).subscribeOn(CLEANER)
            .retryWhen(Retry.fixedDelay(Long.MAX_VALUE,Duration.ofSeconds(2)).doBeforeRetry(signal->{
                runtime.cleanupFailures.incrementAndGet();
                if(signal.totalRetries()%30==0)
                    LOG.warn("容器清理未确认 task={} attempt={} count={} type={}",id,attempt,
                        signal.totalRetries()+1,signal.failure().getClass().getSimpleName());
            }));
    }
}

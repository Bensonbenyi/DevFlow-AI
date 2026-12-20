/** 独立执行进程仅启动受认证的 HTTPS 入口和容器看门狗，不装配控制面或数据库。 */
package io.devflow.remote;

import com.sun.net.httpserver.*;
import io.devflow.domain.*;
import io.devflow.worker.*;
import java.net.*;
import java.nio.file.*;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.*;
import javax.net.ssl.*;
import static io.devflow.remote.Protocol.*;
import static io.devflow.worker.Worker.JSON;

public final class NodeServer implements AutoCloseable {
    private final WorkerRuntime runtime;
    private final HttpsServer server;
    private final Path state;
    private final byte[] authorization;
    private final ScheduledExecutorService timer=Executors.newSingleThreadScheduledExecutor();
    private final ExecutorService requests=Executors.newFixedThreadPool(4);
    private volatile Key active;
    private volatile long expires;
    private volatile ContainerSession session;
    private int sequence;

    /** 独立部署仅需 TLS、节点身份、租约目录、镜像与内部认证配置。 */
    public static void main(String[] args)throws Exception{
        var env=System.getenv();
        var node=new NodeServer(new InetSocketAddress(env.getOrDefault("NODE_BIND","127.0.0.1"),
            Integer.parseInt(env.getOrDefault("NODE_PORT","9443"))),Path.of(env.get("NODE_TLS_STORE")),
            env.get("NODE_TLS_PASSWORD"),env.get("NODE_TOKEN"),Path.of(env.get("NODE_STATE")),
            new WorkerRuntime(env.get("NODE_ID"),env.getOrDefault("NODE_IMAGE","devflow-worker:i04")));
        Runtime.getRuntime().addShutdownHook(new Thread(node::close));
    }

    /** 先清理本节点上次留下的容器再开放端口。 */
    public NodeServer(InetSocketAddress address,Path certificate,String password,String token,Path state,WorkerRuntime runtime)throws Exception{
        Failure.require(token!=null&&token.matches("[a-zA-Z0-9_-]{32,128}"),"NODE_CONFIG");
        this.runtime=runtime;
        this.state=Files.createDirectories(state);
        authorization=("Bearer "+token).getBytes(java.nio.charset.StandardCharsets.UTF_8);
        var keys=KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        keys.init(KeyStore.getInstance(certificate.toFile(),password.toCharArray()),password.toCharArray());
        var context=SSLContext.getInstance("TLS");
        context.init(keys.getKeyManagers(),null,null);
        for(String name:ContainerSession.docker("ps","-a","--format","{{.Names}}","--filter=label=devflow.instance="+runtime.instance).lines().toList()){
            if(name.matches("devflow-"+runtime.instance+"-[0-9]+-[0-9]+")){
                String[] parts=name.substring(9+runtime.instance.length()).split("-");
                new ContainerSession(runtime,Long.parseLong(parts[0]),Integer.parseInt(parts[1])).remove();
            }
        }
        server=HttpsServer.create(address,8);
        server.setHttpsConfigurator(new HttpsConfigurator(context));
        server.createContext("/v1/execute",this::handle);
        server.setExecutor(requests);
        timer.scheduleWithFixedDelay(this::reap,1,1,TimeUnit.SECONDS);
        server.start();
    }

    /** 返回实际监听地址，便于隔离测试使用动态端口。 */
    public int port(){return server.getAddress().getPort();}

    /** 只处理有界、已认证请求，异常回复不包含动作正文和诊断堆栈。 */
    private void handle(HttpExchange exchange){
        try(exchange){
            var auth=exchange.getRequestHeaders().getFirst("Authorization");
            if(!"POST".equals(exchange.getRequestMethod())||!MessageDigest.isEqual(authorization,
                Objects.toString(auth,"").getBytes(java.nio.charset.StandardCharsets.UTF_8))){
                exchange.sendResponseHeaders(403,-1);
                return;
            }
            byte[] bytes=exchange.getRequestBody().readNBytes(LIMIT+1);
            if(bytes.length>LIMIT){exchange.sendResponseHeaders(413,-1);return;}
            Frame f=JSON.readValue(bytes,Frame.class);
            String value=null,error=null;
            try{value=execute(f);}
            catch(Exception e){error=e instanceof Failure&&Worker.ERRORS.contains(e.getMessage())?e.getMessage():"INTERRUPTED";}
            byte[] result=JSON.writeValueAsBytes(new Reply(1,f.key(),f.op(),f.seq(),value,error));
            exchange.getResponseHeaders().set("Content-Type","application/json");
            exchange.sendResponseHeaders(200,result.length);
            exchange.getResponseBody().write(result);
        }catch(Exception ignored){/* 断开或无效的请求由租约超时兜底。 */}
    }

    /** 持久保留已用代次标记，迟到的准备帧不能在停止或重启后重新启动。 */
    synchronized String execute(Frame f)throws Exception{
        Key k=f.key();
        long now=System.currentTimeMillis();
        Failure.require(f.v()==1&&k.task()>0&&k.attempt()>0&&k.lease()!=null,"INTERRUPTED");
        Path marker=state.resolve(k.task()+"-"+k.attempt());
        if("stop".equals(f.op())){
            if(Files.exists(marker))Failure.require(Files.readString(marker).equals(k.lease().toString()),"INTERRUPTED");
            else Files.writeString(marker,k.lease().toString(),StandardOpenOption.CREATE_NEW);
            if(k.equals(active))stop();
            return "STOPPED";
        }
        Failure.require(f.until()>now&&f.until()<=now+15000,"INTERRUPTED");
        if("prepare".equals(f.op())){
            Failure.require(active==null&&f.seq()==1,"INTERRUPTED");
            Files.writeString(marker,k.lease().toString(),StandardOpenOption.CREATE_NEW);
            session=new ContainerSession(runtime,k.task(),k.attempt());
            expires=f.until();
            active=k;
            sequence=1;
            session.prepare(f.files(),f.directory());
            return runtime.imageId;
        }
        Failure.require(k.equals(active)&&now<expires,"INTERRUPTED");
        if("heartbeat".equals(f.op())){
            expires=Math.max(expires,f.until());
            return "LIVE";
        }
        Failure.require(f.seq()==sequence+1,"INTERRUPTED");
        sequence++;
        return switch(f.op()){
            case "action" -> session.act(f.action());
            case "preview" -> session.preview();
            case "collect" -> session.collect();
            case "repair" -> session.next(f.files(),f.patch(),false);
            case "verify" -> session.next(f.files(),f.patch(),true);
            default -> throw new Failure("TOOL_DENIED");
        };
    }

    /** 回收失败时保留占用标志，让看门狗重试。 */
    private void stop()throws Exception{
        session.remove();
        active=null;
        session=null;
    }

    /** 控制面失联时独立停止执行，禁止自行领取下一代。 */
    private void reap(){
        // 不等待阻塞中的工具读取释放节点锁，先关闭这一代的管道。
        var current=session;
        if(current!=null&&active!=null&&System.currentTimeMillis()>=expires){
            try{
                current.remove();
                synchronized(this){
                    if(session==current){active=null;session=null;}
                }
            }catch(Exception ignored){/* 下轮继续确认。 */}
        }
    }

    /** 关闭端口后再清理当前容器。 */
    public void close(){
        server.stop(0);
        requests.shutdownNow();
        timer.shutdownNow();
        expires=0;
        reap();
    }
}

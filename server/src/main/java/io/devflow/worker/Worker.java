/** 独立容器入口，只通过有界 JSON Lines 处理一个任务，不加载 Spring 或数据源。 */
package io.devflow.worker;
import io.devflow.domain.Action;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;

import java.io.*;
import java.nio.file.Path;
import java.util.*;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

public final class Worker {
    public static final JsonMapper JSON=JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    public static final int MAX_STEPS=12;
    public static final int LIMIT=512*1024;
    public static final Set<String> ERRORS=Set.of("TOOL_DENIED","SENSITIVE_CONTENT","DIFF_BLOCKED",
        "NO_CHANGES","PREPARE_FAILED","ARTIFACT_FAILED","AGENT_FAILED");

    /** 执行代次来自受信启动参数，每一帧都必须与其一致。 */
    public record Channel(long taskId,int attempt,InputStream in,OutputStream out){
        /** 写完一行立即刷新，防止双向管道互等。 */
        void send(String type,Object payload)throws IOException{
            byte[] data=JSON.writeValueAsBytes(Map.of("v",1,"taskId",taskId,"attempt",attempt,
                "type",type,"payload",payload));
            Failure.require(data.length<=LIMIT,"TOOL_DENIED");
            out.write(data);
            out.write(10);
            out.flush();
        }

        /** 在分配完整 JSON 树前限制字节数，拒绝截断、旧代次和未知版本。 */
        JsonNode receive()throws IOException{
            var buffer=new ByteArrayOutputStream();
            for(int b;(b=in.read())!=10;){
                if(b<0||buffer.size()>=LIMIT)throw new IOException();
                buffer.write(b);
            }
            var node=JSON.readTree(buffer.toByteArray());
            if(node==null||node.size()!=5||!node.has("payload")||!node.path("type").isString()
                ||!node.path("v").toString().equals("1")
                ||!node.path("taskId").toString().equals(Long.toString(taskId))
                ||!node.path("attempt").toString().equals(Integer.toString(attempt)))throw new IOException();
            return node;
        }

        /** 回复必须对应当前动作，错误只允许返回固定代码。 */
        String request(String type,Object payload)throws IOException{
            send(type,payload);
            var response=receive();
            if(!response.path("payload").isString())throw new IOException();
            String value=response.get("payload").asString();
            String reply=response.get("type").asString();
            if(reply.equals("error")&&ERRORS.contains(value))throw new Failure(value);
            if(!reply.equals(type))throw new IOException();
            Command.safe(value);
            return value;
        }
    }

    /** 按准备、最多十二次动作、一次收集的顺序执行，异常时丢弃诊断原文。 */
    public static void main(String[] args)throws Exception{
        var pipe=new Channel(Long.parseLong(args[0]),Integer.parseInt(args[1]),
            new BufferedInputStream(System.in),System.out);
        java.nio.file.Files.createDirectory(Path.of(System.getenv("HOME")));
        var tools=new FileTools(Path.of("/tmp/task"));
        try{
            var init=pipe.receive();
            Failure.require("prepare".equals(init.get("type").asString()),"PREPARE_FAILED");
            var data=init.get("payload");
            Failure.require(data.path("count").isInt()&&data.path("directory").isBoolean(),"PREPARE_FAILED");
            int count=data.get("count").asInt();
            Failure.require(count>0&&count<=128,"PREPARE_FAILED");
            pipe.send("prepare","OK");
            var baseline=new LinkedHashMap<String,String>();
            for(int i=0;i<count;i++){
                var frame=pipe.receive();
                var entry=frame.get("payload");
                FileTools.fields(entry,"file","text");
                String text=entry.get("text").asString();
                Failure.require(frame.get("type").asString().equals("file")&&text.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=32768
                    &&baseline.put(entry.get("file").asString(),text)==null,"PREPARE_FAILED");
                if(i==count-1)tools.prepare(baseline,data.get("directory").asBoolean());
                pipe.send("file","OK");
            }
            // 模式只能由控制面在首帧指定，模型动作没有执行命令的入口。
            String mode=data.path("mode").asString("edit");
            if(!mode.equals("edit")){
                Failure.require(Set.of("verify","repair").contains(mode)&&baseline.keySet().equals(Set.of("Greeting.java")),"TOOL_DENIED");
                var patch=pipe.receive();
                Failure.require("patch".equals(patch.path("type").asString())&&patch.path("payload").isString(),"TOOL_DENIED");
                Path root=Path.of("/tmp/task");
                OfflineCheck.apply(root,new String(Base64.getDecoder().decode(patch.get("payload").asString()),java.nio.charset.StandardCharsets.UTF_8));
                if(mode.equals("verify")){
                    pipe.send("patch",OfflineCheck.verify(root));
                    return;
                }
                pipe.send("patch","OK");
            }
            boolean previewed=false;
            for(int step=1;step<=MAX_STEPS;step++){
                var frame=pipe.receive();
                // 只允许控制面在编辑过程中取一次候选补丁，禁止把它作为工具调用。
                if("preview".equals(frame.get("type").asString())&&!previewed){
                    previewed=true;
                    pipe.send("preview",tools.collect());
                    frame=pipe.receive();
                }
                var action=frame.get("payload");
                Failure.require("action".equals(frame.get("type").asString())&&action.size()==2
                    &&action.path("name").isString(),"TOOL_DENIED");
                String name=action.get("name").asString();
                pipe.send("action",tools.act(new Action(name,action.get("args"),null,null)));
                if(name.equals("finish")){
                    Failure.require("collect".equals(pipe.receive().get("type").asString()),"ARTIFACT_FAILED");
                    // 编码后分帧，避免 JSON 转义膨胀或拆断 UTF-8 字符。
                    String encoded=Base64.getEncoder().encodeToString(tools.collect().getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    for(int i=0;i<encoded.length();i+=262144)
                        pipe.send("collect",encoded.substring(i,Math.min(i+262144,encoded.length())));
                    pipe.send("collect","");
                    return;
                }
            }
        }catch(Failure e){
            pipe.send("error",ERRORS.contains(e.getMessage())?e.getMessage():"AGENT_FAILED");
        }
    }
}

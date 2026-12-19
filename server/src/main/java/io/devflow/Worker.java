/** 独立容器入口，只通过有界 JSON Lines 处理一个任务，不加载 Spring 或数据源。 */
package io.devflow;

import java.io.*;
import java.nio.file.Path;
import java.util.*;
import tools.jackson.databind.*;
import tools.jackson.databind.json.JsonMapper;

final class Worker {
    static final JsonMapper JSON=JsonMapper.builder()
        .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS)
        .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY).build();
    static final int LIMIT=512*1024;
    static final Set<String> ERRORS=Set.of("TOOL_DENIED","SENSITIVE_CONTENT","DIFF_BLOCKED",
        "NO_CHANGES","PREPARE_FAILED","ARTIFACT_FAILED","AGENT_FAILED");

    /** 执行代次来自受信启动参数，每一帧都必须与其一致。 */
    record Channel(long taskId,int attempt,InputStream in,OutputStream out){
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

    /** 按准备、最多八次动作、一次收集的顺序执行，异常时丢弃诊断原文。 */
    public static void main(String[] args)throws Exception{
        var pipe=new Channel(Long.parseLong(args[0]),Integer.parseInt(args[1]),
            new BufferedInputStream(System.in),System.out);
        java.nio.file.Files.createDirectory(Path.of(System.getenv("HOME")));
        var tools=new FileTools(Path.of("/tmp/task"));
        try{
            var init=pipe.receive();
            Failure.require("prepare".equals(init.get("type").asString()),"PREPARE_FAILED");
            var data=init.get("payload");
            FileTools.fields(data,"file","text");
            tools.prepare(data.get("file").asString(),data.get("text").asString());
            pipe.send("prepare","OK");
            for(int step=1;step<=8;step++){
                var frame=pipe.receive();
                var action=frame.get("payload");
                Failure.require("action".equals(frame.get("type").asString())&&action.size()==2
                    &&action.path("name").isString(),"TOOL_DENIED");
                String name=action.get("name").asString();
                pipe.send("action",tools.act(new Action(name,action.get("args"),null,null)));
                if(name.equals("finish")){
                    Failure.require("collect".equals(pipe.receive().get("type").asString()),"ARTIFACT_FAILED");
                    pipe.send("collect",tools.collect());
                    return;
                }
            }
        }catch(Failure e){
            pipe.send("error",ERRORS.contains(e.getMessage())?e.getMessage():"AGENT_FAILED");
        }
    }
}

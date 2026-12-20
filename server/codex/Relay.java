/** 隔离容器内只接收本机 Responses 请求，凭据由容器外的固定出口添加。 */
import com.sun.net.httpserver.*;
import java.io.*;
import java.net.*;
import java.nio.file.*;
import java.util.Base64;
import static java.nio.charset.StandardCharsets.UTF_8;

public final class Relay {
    private static final BufferedReader input=new BufferedReader(new InputStreamReader(System.in,UTF_8));

    /** 只转发有界请求体，地址、路径和请求头不能由 CLI 指定。 */
    private static void relay(HttpExchange exchange)throws IOException{
        try(exchange){
            if(!"POST".equals(exchange.getRequestMethod())||!"/v1/responses".equals(exchange.getRequestURI().getPath())){
                exchange.sendResponseHeaders(403,-1);
                return;
            }
            byte[] data=exchange.getRequestBody().readNBytes(524289);
            if(data.length>524288){exchange.sendResponseHeaders(413,-1);return;}
            System.out.println("REQUEST "+Base64.getEncoder().encodeToString(data));
            byte[] result=Base64.getDecoder().decode(input.readLine());
            exchange.getResponseHeaders().set("Content-Type","text/event-stream");
            exchange.sendResponseHeaders(200,result.length);
            exchange.getResponseBody().write(result);
        }
    }

    /** 非交互执行，标准输出只传递 CLI 的 JSON 事件和代理请求。 */
    public static void main(String[] args)throws Exception{
        Files.createDirectories(Path.of("/tmp/codex"));
        Files.writeString(Path.of("/tmp/schema.json"),"""
            {"type":"object","properties":{"content":{"type":"string"}},"required":["content"],"additionalProperties":false}
            """);
        var server=HttpServer.create(new InetSocketAddress("127.0.0.1",8941),1);
        server.createContext("/",Relay::relay);
        server.start();
        try{
            byte[] prompt=Base64.getDecoder().decode(input.readLine());
            var process=new ProcessBuilder("/usr/local/bin/codex","exec","--json","--ephemeral","--ignore-user-config",
                "--skip-git-repo-check","--sandbox","read-only","--output-schema","/tmp/schema.json","-m","gpt-5.4-mini",
                "-c","model_provider=\"relay\"","-c","model_providers.relay={name=\"relay\",base_url=\"http://127.0.0.1:8941/v1\",wire_api=\"responses\",request_max_retries=0,stream_max_retries=0}",
                "-c","features.shell_tool=false","-").redirectError(ProcessBuilder.Redirect.DISCARD).start();
            try(var out=process.getOutputStream()){out.write(prompt);}
            // 每条输出单独加前缀，禁止 CLI 输出伪造代理请求。
            try(var in=process.getInputStream()){
                var line=new ByteArrayOutputStream();
                for(int b;(b=in.read())!=-1;){
                    if(b==10){
                        System.out.println("EVENT "+line.toString(UTF_8));
                        line.reset();
                    }else{
                        if(line.size()>=131072)throw new IOException();
                        line.write(b);
                    }
                }
                if(line.size()!=0||process.waitFor()!=0)throw new IOException();
            }
        }finally{server.stop(0);}
    }
}

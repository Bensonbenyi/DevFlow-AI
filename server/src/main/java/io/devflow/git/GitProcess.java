/** 用参数数组启动受限 Git 子进程，文件工具不依赖 Spring。 */
package io.devflow.git;
import io.devflow.domain.Failure;

import java.io.*;
import java.nio.*;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

public final class GitProcess {
    /** 以参数数组调用 Git，隔离环境变量并限制输出和执行时间。 */
    public static String git(Path dir,String... args) throws Exception {
        return run(dir,null,args);
    }

    /** 仅为 check-ignore 提供有界的路径列表，退出码 1 表示没有匹配项。 */
    public static String run(Path dir,String paths,String... args)throws Exception{
        List<String> cmd=new ArrayList<>(List.of("git","--literal-pathspecs","-c","protocol.allow=never",
            "-c","core.autocrlf=false","-c","http.followRedirects=false","-c","http.sslVerify=true","-c","credential.helper="));
        // check-ignore 不支持 literal 魔法标志。路径已按白名单校验并经 NUL 分隔的标准输入传递。
        if(paths!=null)cmd.remove("--literal-pathspecs");
        cmd.addAll(List.of(args));
        var pb=new ProcessBuilder(cmd).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env=pb.environment();
        env.keySet().removeIf(k->!Set.of("PATH","SYSTEMROOT","WINDIR","TEMP","TMP","HOME","USERPROFILE","COMSPEC","PATHEXT").contains(k.toUpperCase(Locale.ROOT)));
        env.put("GIT_CONFIG_NOSYSTEM","1");
        env.put("GIT_CONFIG_GLOBAL",File.separatorChar=='\\'?"NUL":"/dev/null");
        env.put("GIT_TERMINAL_PROMPT","0");
        if(cmd.contains("fetch") && !cmd.contains("protocol.file.allow=always")){
            String ask=System.getenv("DEVFLOW_ASKPASS"),key=System.getenv("DEVFLOW_SSH_KEY");
            if(cmd.contains("protocol.https.allow=always")&&ask!=null&&!ask.isBlank()) env.put("GIT_ASKPASS",ask);
            String ssh="ssh -F none -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=10";
            String hosts=System.getenv("DEVFLOW_KNOWN_HOSTS");
            if(cmd.contains("protocol.ssh.allow=always") && hosts!=null && !hosts.isBlank()){
                Failure.require(hosts.matches("[a-zA-Z0-9_./: \\\\-]+"),"INVALID_HOSTS_PATH");
                ssh+=" -o GlobalKnownHostsFile=none -o UserKnownHostsFile=\""+hosts.replace('\\','/')+"\"";
            }
            if(cmd.contains("protocol.ssh.allow=always") && key!=null && !key.isBlank()){
                Failure.require(key.matches("[a-zA-Z0-9_./: \\\\-]+"),"INVALID_KEY_PATH");
                ssh+=" -o IdentitiesOnly=yes -i \""+key.replace('\\','/')+"\"";
            }
            env.put("GIT_SSH_COMMAND",ssh);
        }
        Process proc=pb.start();

        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            Future<byte[]> output=threads.submit(()->{
                var input=proc.getInputStream();
                byte[] data=input.readNBytes(1048577);
                if(data.length>1048576)input.transferTo(OutputStream.nullOutputStream());
                return data;
            });
            try {
                try(var stdin=proc.getOutputStream()){
                    if(paths!=null)stdin.write(paths.getBytes(StandardCharsets.UTF_8));
                }
                if(!proc.waitFor(30,TimeUnit.SECONDS) || (proc.exitValue()!=0&&(paths==null||proc.exitValue()!=1))) throw new IOException("git failed");
                byte[] bytes=output.get(2,TimeUnit.SECONDS);
                Failure.require(bytes.length<=1048576,"DIFF_BLOCKED");
                return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
            } finally {
                if(proc.isAlive()){
                    proc.descendants().forEach(ProcessHandle::destroyForcibly);
                    proc.destroyForcibly().waitFor();
                }
            }
        }
    }
}

/** 用参数数组启动受限 Git 子进程，文件工具不依赖 Spring。 */
package io.devflow;

import java.io.*;
import java.nio.*;
import java.nio.file.Path;
import java.nio.charset.StandardCharsets;
import java.util.*;
import java.util.concurrent.*;

final class GitProcess {
    /** 以参数数组调用 Git，隔离环境变量并限制输出和执行时间。 */
    static String git(Path dir,String... args) throws Exception {
        List<String> cmd=new ArrayList<>(List.of("git","--literal-pathspecs","-c","protocol.allow=never",
            "-c","core.autocrlf=false","-c","http.followRedirects=false","-c","http.sslVerify=true","-c","credential.helper="));
        cmd.addAll(List.of(args));
        var pb=new ProcessBuilder(cmd).directory(dir.toFile()).redirectError(ProcessBuilder.Redirect.DISCARD);
        var env=pb.environment();
        env.keySet().removeIf(k->!Set.of("PATH","SYSTEMROOT","WINDIR","TEMP","TMP","HOME","USERPROFILE","COMSPEC","PATHEXT").contains(k.toUpperCase(Locale.ROOT)));
        env.put("GIT_CONFIG_NOSYSTEM","1");
        env.put("GIT_CONFIG_GLOBAL",File.separatorChar=='\\'?"NUL":"/dev/null");
        env.put("GIT_TERMINAL_PROMPT","0");
        if(cmd.contains("fetch")){
            String ask=System.getenv("DEVFLOW_ASKPASS"),key=System.getenv("DEVFLOW_SSH_KEY");
            if(ask!=null&&!ask.isBlank()) env.put("GIT_ASKPASS",ask);
            String ssh="ssh -F none -o BatchMode=yes -o StrictHostKeyChecking=yes -o ConnectTimeout=10";
            if(key!=null && !key.isBlank()){
                Failure.require(key.matches("[a-zA-Z0-9_./: \\\\-]+"),"INVALID_KEY_PATH");
                ssh+=" -o IdentitiesOnly=yes -i \""+key.replace('\\','/')+"\"";
            }
            env.put("GIT_SSH_COMMAND",ssh);
        }
        Process proc=pb.start();
        proc.getOutputStream().close();
        try(var threads=Executors.newVirtualThreadPerTaskExecutor()){
            Future<byte[]> output=threads.submit(()->proc.getInputStream().readNBytes(1048577));
            try {
                if(!proc.waitFor(30,TimeUnit.SECONDS) || proc.exitValue()!=0) throw new IOException("git failed");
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

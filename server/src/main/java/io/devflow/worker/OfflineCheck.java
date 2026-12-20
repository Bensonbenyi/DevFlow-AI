/** 只在独立离线容器内应用候选补丁，测试入口来自只读镜像。 */
package io.devflow.worker;

import io.devflow.git.GitProcess;
import java.nio.file.*;
import java.util.concurrent.TimeUnit;

final class OfflineCheck {
    /** 在原提交的干净副本上应用完整补丁，不信任模型提供的文件名或命令。 */
    static void apply(Path root,String patch)throws Exception{
        Path input=Files.writeString(Path.of("/tmp/change.patch"),patch);
        GitProcess.git(root,"apply","--whitespace=nowarn",input.toString());
    }

    /** 关闭注解处理器，不向控制面转发编译器诊断或被测程序的输出。 */
    static String verify(Path root)throws Exception{
        if(!run(root,"javac","-J-Xmx128m","-proc:none","-d",".","Greeting.java","/opt/Check.java"))
            return "COMPILE_FAILED";
        return run(root,"java","-Xmx128m","-ea","-cp",".","Check")?"PASS":"CHECK_FAILED";
    }

    /** 只有受信入口正常执行并返回成功才能通过，超时强制回收。 */
    private static boolean run(Path root,String... args)throws Exception{
        var builder=new ProcessBuilder(args).directory(root.toFile())
            .redirectError(ProcessBuilder.Redirect.DISCARD);
        builder.environment().clear();
        var child=builder.start();
        child.getOutputStream().close();
        if(!child.waitFor(10,TimeUnit.SECONDS)){
            child.destroyForcibly().waitFor();
            return false;
        }
        // 排除提前 System.exit(0) 及输出异常，不保存程序的自由文本。
        if(child.exitValue()!=0)return false;
        if(args[0].equals("javac"))return true;
        return java.util.Arrays.equals(child.getInputStream().readNBytes(32),
            "4 checks passed\n".getBytes(java.nio.charset.StandardCharsets.UTF_8));
    }
}

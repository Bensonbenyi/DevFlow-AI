/** 在独立 Git 索引中比较可信快照和最终树，完全忽略工作副本的提交、配置与暂存区。 */
package io.devflow.worker;
import io.devflow.domain.Command;
import io.devflow.domain.Failure;
import io.devflow.git.GitProcess;

import java.nio.file.*;
import java.util.*;
import static io.devflow.git.GitProcess.git;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;

final class PatchCollector {
    /** 仅在临时目录内执行固定 Git 操作，最终用原始索引验证整份补丁。 */
    static String collect(Path dir,Map<String,String> original,boolean directory)throws Exception{
        Path clean=Files.createTempDirectory("devflow-index-");
        try{
            git(clean,"init","--template=");
            for(var entry:original.entrySet()){
                Path target=clean.resolve(entry.getKey());
                Files.createDirectories(target.getParent());
                Files.writeString(target,entry.getValue());
            }
            git(clean,"add","-f","--",".");
            String base=git(clean,"write-tree").strip();
            var paths=files(dir,original,directory);
            // 只使用基准版本的忽略规则，已跟踪路径即使匹配也必须收录。
            if(directory&&!paths.isEmpty()){
                String ignored=GitProcess.run(clean,String.join("\0",paths)+"\0","check-ignore","--stdin","-z");
                paths.removeAll(Arrays.asList(ignored.split("\0")));
            }
            for(String name:original.keySet())Files.delete(clean.resolve(name));
            git(clean,"read-tree","--empty");
            for(String path:paths){
                Path source=dir.resolve(path);
                Failure.require(Files.size(source)<=32768,"DIFF_BLOCKED");
                String text=Files.readString(source);
                FileTools.checkOutput(text);
                Path target=clean.resolve(path);
                Files.createDirectories(target.getParent());
                Files.writeString(target,text);
            }
            git(clean,"add","-Af","--",".");
            String diff=git(clean,"-c","core.quotePath=false","diff","--cached","--no-renames",
                "--no-ext-diff","--no-textconv",base,"--",".");
            Failure.require(!diff.isBlank(),"NO_CHANGES");
            Command.safe(diff);
            git(clean,"read-tree",base);
            Files.writeString(clean.resolve(".git/change.patch"),diff);
            git(clean,"apply","--cached","--check",".git/change.patch");
            return diff;
        }catch(java.nio.charset.CharacterCodingException ex){
            throw new Failure("DIFF_BLOCKED");
        }catch(Failure ex){
            throw new Failure("NO_CHANGES".equals(ex.getMessage())?"NO_CHANGES":"DIFF_BLOCKED");
        }finally{
            try(var walk=Files.walk(clean)){
                for(Path path:walk.sorted(Comparator.reverseOrder()).toList()){
                    if(java.io.File.separatorChar=='\\')Files.setAttribute(path,"dos:readonly",false);
                    Files.delete(path);
                }
            }
        }
    }

    /** 不跟随链接，先核对路径和文件类型，再读取任何内容。 */
    private static Set<String> files(Path dir,Map<String,String> original,boolean directory)throws Exception{
        Set<String> paths=new TreeSet<>();
        try(var walk=Files.walk(dir)){
            for(var it=walk.iterator();it.hasNext();){
                Path p=it.next();
                if(p.startsWith(dir.resolve(".git")))continue;
                if(Files.isDirectory(p,NOFOLLOW_LINKS))continue;
                String name=dir.relativize(p).toString().replace(java.io.File.separatorChar,'/');
                Failure.require(Files.isRegularFile(p,NOFOLLOW_LINKS)&&(directory||original.containsKey(name))
                    &&paths.size()<256,"DIFF_BLOCKED");
                Command.validateEntry(name);
                paths.add(name);
            }
        }
        Failure.require(directory||paths.equals(original.keySet()),"DIFF_BLOCKED");
        return paths;
    }
}

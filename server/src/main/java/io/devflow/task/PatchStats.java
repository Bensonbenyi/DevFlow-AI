/** 解析平台禁用重命名、保留 UTF-8 路径的统一补丁，统计实际变更行，排除文件头。 */
package io.devflow.task;

import java.util.*;

public record PatchStats(String path,String kind,int added,int deleted){
    /** 同一路径在 Git 头中出现两次，按长度切分以兼容包含空格的文件名。 */
    public static List<PatchStats> parse(String patch){
        var result=new ArrayList<PatchStats>();
        for(String section:patch.split("(?m)(?=^diff --git )")){
            if(!section.startsWith("diff --git a/"))continue;
            String header=section.substring(13,section.indexOf('\n'));
            String path=header.substring(0,(header.length()-3)/2);
            String kind="modified";
            int added=0,deleted=0;
            boolean hunk=false;
            for(String line:section.split("\n")){
                if(line.startsWith("new file mode "))kind="added";
                if(line.startsWith("deleted file mode "))kind="deleted";
                if(line.startsWith("@@ "))hunk=true;
                if(hunk&&line.startsWith("+"))added++;
                if(hunk&&line.startsWith("-"))deleted++;
            }
            result.add(new PatchStats(path,kind,added,deleted));
        }
        return result;
    }
}

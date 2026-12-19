/** 容器与本机契约测试共用的文件工具，只操作本次授权的独立副本。 */
package io.devflow;

import java.nio.file.*;
import java.util.*;
import tools.jackson.databind.JsonNode;
import static java.nio.file.LinkOption.NOFOLLOW_LINKS;
import static java.nio.charset.StandardCharsets.UTF_8;

final class FileTools {
    private final Path dir;
    private final Map<String,String> original=new TreeMap<>();
    private final Set<String> files=new TreeSet<>(),read=new HashSet<>();
    private boolean directory;

    /** 固定工具根目录，后续所有相对路径均以它为准。 */
    FileTools(Path dir){this.dir=dir.toAbsolutePath().normalize();}

    /** 单文件模式不接受模型提供路径。 */
    void prepare(String relative,String text)throws Exception{
        prepare(Map.of(relative,text),false);
    }

    /** 允许基准忽略规则参与采集，禁止隐藏目录和 Git 元数据。 */
    static void validateEntry(String path){
        if(path.equals(".gitignore")||path.endsWith("/.gitignore"))
            Command.path(path.substring(0,path.length()-10)+"gitignore");
        else Command.path(path);
    }

    /** 从已验证的提交建立工作树，原始文本单独保存，不使用副本索引。 */
    void prepare(Map<String,String> baseline,boolean directory)throws Exception{
        Failure.require(original.isEmpty()&&!baseline.isEmpty()&&(directory||baseline.size()==1),"PREPARE_FAILED");
        this.directory=directory;
        Files.createDirectories(dir);
        for(var entry:baseline.entrySet()){
            String name=entry.getKey(),text=entry.getValue();
            validateEntry(name);
            Command.safe(text);
            Path file=resolve(name);
            Files.createDirectories(file.getParent());
            Files.writeString(file,text,StandardOpenOption.CREATE_NEW);
            original.put(name,text);
            files.add(name);
        }
    }

    /** 逐级检查现有路径，拒绝链接、非目录父节点与规范化后越界的目标。 */
    private Path resolve(String name){
        Path file=dir.resolve(name).normalize();
        Failure.require(file.startsWith(dir)&&!Files.isSymbolicLink(dir),"TOOL_DENIED");
        Path p=dir;
        for(Path part:dir.relativize(file)){
            p=p.resolve(part);
            Failure.require(!Files.isSymbolicLink(p)&&(p.equals(file)||Files.notExists(p,NOFOLLOW_LINKS)
                ||Files.isDirectory(p,NOFOLLOW_LINKS)),"TOOL_DENIED");
        }
        return file;
    }

    /** 列举与搜索只查看已授权路径。替换权限按文件独立记录。 */
    String act(Action action)throws Exception{
        var a=action.args();
        String tool=action.name();
        if(tool.equals("finish")){
            fields(a,"summary");
            Failure.require(!read.isEmpty(),"TOOL_DENIED");
            return "DONE";
        }
        if(directory&&tool.equals("list_files")){
            fields(a);
            return String.join("\n",files);
        }
        if(directory&&tool.equals("search")){
            fields(a,"query");
            String query=a.get("query").asString();
            Failure.require(!query.isBlank(),"TOOL_DENIED");
            var hits=new ArrayList<String>();
            for(String path:files){
                String[] lines=readText(resolve(path)).split("\n");
                for(int i=0;i<lines.length&&hits.size()<64;i++)
                    if(lines[i].contains(query))hits.add(path+":"+(i+1));
                if(hits.size()==64)break;
            }
            return String.join("\n",hits);
        }
        String name=original.keySet().iterator().next();
        if(directory){
            Failure.require(a!=null&&a.path("path").isString(),"TOOL_DENIED");
            name=a.get("path").asString();
            try{validateEntry(name);}catch(Failure ex){throw new Failure("TOOL_DENIED");}
            if(tool.equals("create_file")){
                fields(a,"path","content");
                Path file=resolve(name);
                Failure.require(!files.contains(name)&&Files.notExists(file,NOFOLLOW_LINKS),"TOOL_DENIED");
                String content=a.get("content").asString();
                checkOutput(content);
                Files.createDirectories(file.getParent());
                Files.writeString(file,content,StandardOpenOption.CREATE_NEW);
                files.add(name);
                return "OK";
            }
            Failure.require(files.contains(name),"TOOL_DENIED");
            var args=(tools.jackson.databind.node.ObjectNode)a.deepCopy();
            args.remove("path");
            action=new Action(tool,args,null,null);
        }
        String result=execute(resolve(name),action,read.contains(name));
        if(tool.equals("read_file"))read.add(name);
        return result;
    }

    /** 读取前确认普通文件与大小，禁止向模型返回敏感文本。 */
    private static String readText(Path file)throws Exception{
        Failure.require(Files.isRegularFile(file,NOFOLLOW_LINKS)&&Files.size(file)<=32768,"TOOL_DENIED");
        String text=Files.readString(file);
        Command.safe(text);
        return text;
    }

    /** 以可信快照为准收集最终结果。 */
    String collect()throws Exception{return PatchCollector.collect(dir,original,directory);}

    /** 精确校验工具字段集合与字符串类型。 */
    static void fields(JsonNode a,String... names){
        Failure.require(a!=null&&a.isObject()&&a.size()==names.length,"TOOL_DENIED");
        for(String n:names) Failure.require(a.path(n).isString(),"TOOL_DENIED");
    }
    /** 执行授权工具，写入前要求已读取且旧文本只出现一次。 */
    static String execute(Path file,Action action,boolean read)throws Exception{
        JsonNode a=action.args();
        Failure.require(Files.isRegularFile(file,LinkOption.NOFOLLOW_LINKS),"TOOL_DENIED");
        return switch(action.name()){
            case "read_file" -> {fields(a);yield readText(file);}
            case "replace_text" -> {
                fields(a,"old","new");
                String old=a.get("old").asString(),value=a.get("new").asString();
                Failure.require(read&&!old.isEmpty(),"TOOL_DENIED");
                String text=readText(file);
                int index=text.indexOf(old);
                if(index<0||index!=text.lastIndexOf(old))yield "NO_MATCH";
                String edited=text.replace(old,value);
                checkOutput(edited);
                Files.writeString(file,edited,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS);
                yield "OK";
            }
            default -> throw new Failure("TOOL_DENIED");
        };
    }
    /** 产物含敏感信息或二进制标记时，统一按补丁拦截处理。 */
    static void checkOutput(String text){
        Failure.require(text.getBytes(UTF_8).length<=32768&&UTF_8.newEncoder().canEncode(text),"DIFF_BLOCKED");
        try{Command.safe(text);}
        catch(Failure e){throw new Failure("DIFF_BLOCKED");}
    }
}

/** 本机契约测试和容器入口共用的单文件操作，只访问授权副本。 */
package io.devflow;

import java.nio.file.*;
import tools.jackson.databind.JsonNode;
import static io.devflow.GitProcess.git;

final class FileTools {
    private final Path dir;
    private Path file;
    private String original;
    private boolean read;

    /** 使用调用方分配的空目录。 */
    FileTools(Path dir){this.dir=dir;}

    /** 建立唯一授权文件与本地索引，不复制来源仓库配置。 */
    void prepare(String relative,String text)throws Exception{
        Failure.require(file==null,"PREPARE_FAILED");
        new Command("init","local","main",relative,"init","init",null).validate();
        Command.safe(text);
        original=text;
        file=dir.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file,text,StandardOpenOption.CREATE_NEW);
        git(dir,"init","--template=");
        git(dir,"add","--",relative);
    }

    /** 由执行端自行跟踪是否已经读取，不信任外部传入的状态。 */
    String act(Action action)throws Exception{
        String result=execute(file,action,read);
        if(action.name().equals("read_file"))read=true;
        return result;
    }

    /** 对当前副本生成可应用的统一补丁。 */
    String collect()throws Exception{return patch(dir,file,original);}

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
            case "read_file" -> {fields(a);yield Files.readString(file);}
            case "replace_text" -> {
                fields(a,"old","new");
                String old=a.get("old").asString(),value=a.get("new").asString();
                Failure.require(read&&!old.isEmpty(),"TOOL_DENIED");
                String text=Files.readString(file);
                int index=text.indexOf(old);
                if(index<0||index!=text.lastIndexOf(old))yield "NO_MATCH";
                String edited=text.replace(old,value);
                Failure.require(edited.getBytes(java.nio.charset.StandardCharsets.UTF_8).length<=32768,"DIFF_BLOCKED");
                checkOutput(edited);
                Files.writeString(file,edited,StandardOpenOption.WRITE,StandardOpenOption.TRUNCATE_EXISTING,LinkOption.NOFOLLOW_LINKS);
                yield "OK";
            }
            case "finish" -> {fields(a,"summary");Failure.require(read,"TOOL_DENIED");yield "DONE";}
            default -> throw new Failure("TOOL_DENIED");
        };
    }
    /** 产物含敏感信息或二进制标记时，统一按补丁拦截处理。 */
    private static void checkOutput(String text){
        try{Command.safe(text);}
        catch(Failure e){throw new Failure("DIFF_BLOCKED");}
    }

    /** 检查最终文件树，在还原的基准上验证统一补丁。 */
    static String patch(Path dir,Path file,String original)throws Exception{
        try(var paths=Files.walk(dir)){
            Failure.require(paths.filter(p->!p.startsWith(dir.resolve(".git"))).allMatch(p->
                !Files.isSymbolicLink(p)&&(p.equals(file)||Files.isDirectory(p)&&file.startsWith(p))),"DIFF_BLOCKED");
        }
        Failure.require(Files.isRegularFile(file)&&Files.size(file)<=32768,"DIFF_BLOCKED");
        checkOutput(Files.readString(file));
        String diff=git(dir,"diff","--no-ext-diff","--no-textconv","--","." );
        Failure.require(!diff.isBlank(),"NO_CHANGES");
        checkOutput(diff);
        Files.writeString(file,original);
        Files.writeString(dir.resolve(".git/change.patch"),diff);
        git(dir,"apply","--check",".git/change.patch");
        return diff;
    }
}

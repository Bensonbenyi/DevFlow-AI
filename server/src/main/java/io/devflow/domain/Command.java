/** 规范化并校验任务输入。 */
package io.devflow.domain;

import java.util.regex.Pattern;

public record Command(String requestId,String repoId,String branch,String file,String description,
               String acceptanceCriteria,String agent,String title,String scope,String sourceTaskId,String reviewAgent) {
    /** 兼容未选择独立审查的历史请求。 */
    public Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent,
                   String title,String scope,String sourceTaskId){
        this(requestId,repoId,branch,file,description,criteria,agent,title,scope,sourceTaskId,null);
    }
    /** 普通提交没有重做来源。 */
    public Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent,String title,String scope){
        this(requestId,repoId,branch,file,description,criteria,agent,title,scope,null);
    }
    /** 保留旧调用方的单文件语义。 */
    public Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent,String title){
        this(requestId,repoId,branch,file,description,criteria,agent,title,"file");
    }
    /** 只有显式指定目录才允许扩大访问范围。 */
    public boolean directory(){return "directory".equals(scope);}

    /** 允许基准忽略规则参与采集，禁止隐藏目录和 Git 元数据。 */
    public static void validateEntry(String path){
        if(path.equals(".gitignore")||path.endsWith("/.gitignore"))
            Command.path(path.substring(0,path.length()-10)+"gitignore");
        else Command.path(path);
    }

    /** 共用同一份跨平台文件名规则，拒绝隐藏目录和设备名。 */
    public static void path(String file){
        Failure.require(file!=null && file.length()<=220 &&
            file.matches("[\\p{L}0-9_][\\p{L}0-9_. /-]*") &&
            !file.matches("(?i).*(\\.(pem|key|pfx|p12|env)|id_rsa|id_ed25519|credentials|secrets?)$"),"INVALID_PATH");
        for(String part:file.split("/",-1))
            Failure.require(!part.isBlank() && !part.startsWith(".") && !part.endsWith(".") && !part.endsWith(" ")
                && !part.matches("(?i)(con|prn|aux|nul|com[0-9]|lpt[0-9])([.].*)?"),"INVALID_PATH");
        safe(file);
    }
    /** 兼容未指定标题的单文件请求。 */
    public Command(String requestId,String repoId,String branch,String file,String description,String criteria,String agent){
        this(requestId,repoId,branch,file,description,criteria,agent,null);
    }
    public static final Pattern SECRET=Pattern.compile("(?i)-----BEGIN [^-]*PRIVATE KEY|(?:password|passwd|secret|token|api[_-]?key)[\"']?\\s*[:=]\\s*[^\\s]{4,}|(?:sk-|gh[pousr]_|github_pat_|AKIA)[a-zA-Z0-9_-]{12,}|[a-f0-9]{32}\\.[a-zA-Z0-9]{12,}|https?://[^/\\s]+@");
    /** 拒绝二进制标志和可识别的凭据片段。 */
    public static void safe(String s){
        Failure.require(!SECRET.matcher(s).find() && s.indexOf(0)<0,"SENSITIVE_CONTENT");
    }
    /** 校验字段和跨平台相对路径，规范化重试时比较的输入。 */
    public Command validate(){
        Failure.require(reviewAgent==null||reviewAgent.equals("builtin")||reviewAgent.equals("codex"),"UNKNOWN_AGENT");
        Failure.require(agent==null || agent.equals("builtin") || agent.equals("codex"),"UNKNOWN_AGENT");
        Failure.require(requestId!=null && requestId.matches("[a-zA-Z0-9_-]{1,80}") &&
            description!=null && !description.isBlank() && description.length()<=4000 &&
            acceptanceCriteria!=null && !acceptanceCriteria.isBlank() && acceptanceCriteria.length()<=1000,"INVALID_INPUT");
        Failure.require((!"codex".equals(agent)&&!"codex".equals(reviewAgent))||!directory(),"INVALID_SCOPE");
        if(directory())Failure.require(file==null,"INVALID_SCOPE");
        else{
            Failure.require(scope==null||scope.equals("file"),"INVALID_SCOPE");
            path(file);
        }
        Failure.require(sourceTaskId==null||sourceTaskId.matches("[1-9][0-9]{0,17}"),"INVALID_SOURCE");
        safe(requestId); safe(description); safe(acceptanceCriteria);
        String body=description.strip();
        String name=title==null?body.substring(0,body.offsetByCodePoints(0,Math.min(80,body.codePointCount(0,body.length())))):title.strip();
        Failure.require(!name.isBlank() && name.codePointCount(0,name.length())<=80,"INVALID_TITLE");
        safe(name);
        return new Command(requestId,repoId,branch,file,body,acceptanceCriteria.strip(),agent==null?"builtin":agent,name,directory()?"directory":"file",sourceTaskId,reviewAgent);
    }
}

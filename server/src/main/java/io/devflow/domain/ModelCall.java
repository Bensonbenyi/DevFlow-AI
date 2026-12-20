/** 记录模型调用的安全元数据，供事件查询和前端展示，不携带工具参数或原始会话。 */
package io.devflow.domain;


public record ModelCall(int step,String outcome,String reportedModel,Integer totalTokens,String tool,Long elapsedMs){
    public static final java.util.Set<String> SINGLE=java.util.Set.of("read_file","replace_text","finish");
    public static final java.util.Set<String> DIRECTORY=java.util.Set.of("read_file","replace_text","finish","list_files","search","create_file");
    /** 在发起模型请求前持久化轮次，保留超时或中断调用的计数依据。 */
    public static ModelCall started(int step){
        return new ModelCall(step,"STARTED",null,null,null,null);
    }

    /** 只接受已知工具名和安全格式的模型标识，拒绝把自由文本写入事件。 */
    public static ModelCall completed(int step,String outcome,Action action,long start){
        String model=action==null?null:action.model();
        if(model!=null&&(!model.matches("(?i)glm-[a-z0-9._-]{1,64}")||Command.SECRET.matcher(model).find()))model=null;
        String tool=action==null?null:action.name();
        if(tool!=null&&!DIRECTORY.contains(tool))tool="unknown";
        Integer tokens=action==null?null:action.tokens();
        return new ModelCall(step,outcome,model,tokens!=null&&tokens>0?tokens:null,tool,
            (System.nanoTime()-start)/1_000_000);
    }

    /** 为只读取 message 的旧版客户端生成可读摘要。 */
    public String summary(){
        String prefix="sub_review".equals(tool)?"只读子 Agent · ":"independent_review".equals(tool)?"独立审查 · ":"";
        if("STARTED".equals(outcome))return prefix+"第 "+step+" 轮开始调用模型";
        return prefix+"#"+step+" "+(reportedModel==null?"unreported":reportedModel)+" thinking=enabled "+
            (tool==null?"model":tool)+" "+outcome+" "+elapsedMs+"ms"+
            (totalTokens==null?"":" tokens="+totalTokens);
    }
}

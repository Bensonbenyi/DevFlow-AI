/** 记录模型调用的安全元数据，供事件查询和前端展示，不携带工具参数或原始会话。 */
package io.devflow;

record ModelCall(int step,String outcome,String reportedModel,Integer totalTokens,String tool,Long elapsedMs){
    /** 在发起模型请求前持久化轮次，保留超时或中断调用的计数依据。 */
    static ModelCall started(int step){
        return new ModelCall(step,"STARTED",null,null,null,null);
    }

    /** 只接受已知工具名和安全格式的模型标识，拒绝把自由文本写入事件。 */
    static ModelCall completed(int step,String outcome,Action action,long start){
        String model=action==null?null:action.model();
        if(model!=null&&(!model.matches("(?i)glm-[a-z0-9._-]{1,64}")||Command.SECRET.matcher(model).find()))model=null;
        String tool=action==null?null:action.name();
        if(tool!=null&&!BuiltinAgentAdapter.DIRECTORY.contains(tool))tool="unknown";
        Integer tokens=action==null?null:action.tokens();
        return new ModelCall(step,outcome,model,tokens!=null&&tokens>0?tokens:null,tool,
            (System.nanoTime()-start)/1_000_000);
    }

    /** 为只读取 message 的旧版客户端生成可读摘要。 */
    String summary(){
        if("STARTED".equals(outcome))return "第 "+step+" 轮开始调用模型";
        return "#"+step+" "+(reportedModel==null?"unreported":reportedModel)+" thinking=enabled "+
            (tool==null?"model":tool)+" "+outcome+" "+elapsedMs+"ms"+
            (totalTokens==null?"":" tokens="+totalTokens);
    }
}

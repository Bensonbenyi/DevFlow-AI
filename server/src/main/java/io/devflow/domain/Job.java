/** 任务状态快照。 */
package io.devflow.domain;

public record Job(long id,int attempt,Command input,String source,String sha,String status,String phase,
           long version,long seq,java.time.Instant createdAt,java.time.Instant startedAt,String reason,String reviewer,String comment,
           String creator,java.time.Instant reviewedAt,java.time.Instant expiredAt) {
    /** 兼容旧任务快照和测试中的简化构造。 */
    public Job(long id,int attempt,Command input,String source,String sha,String status,String phase,long version,long seq,
        java.time.Instant createdAt,java.time.Instant startedAt,String reason,String reviewer,String comment){
        this(id,attempt,input,source,sha,status,phase,version,seq,createdAt,startedAt,reason,reviewer,comment,"local",null,null);
    }
    /** STOPPING 尚未清理完工作区，只有明确完成结算才能结束事件流或等待。 */
    public boolean settled(){
        return switch(status){
            case "PENDING_REVIEW","ACCEPTED","REJECTED","FAILED","CANCELED" -> true;
            default -> false;
        };
    }
}

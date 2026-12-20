/** 冻结补丁的独立审查记录，两方开销归入同一任务，未报告的用量保留为空。 */
package io.devflow.agent;

public record ReviewReport(String digest,String status,String note,Usage implementation,Usage review) {
    public record Usage(String version,long elapsedMs,int calls,Long tokens){}
}

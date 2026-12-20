/** 会话身份与归属判断。 */
package io.devflow.domain;

public record Actor(String id,String username,boolean admin,long epoch) implements java.io.Serializable {
    /** 只允许管理员和创建人访问完整任务。 */
    public boolean owns(Job job){return admin||id.equals(job.creator());}
}

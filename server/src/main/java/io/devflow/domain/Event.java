/** 可续传的任务事件。 */
package io.devflow.domain;

public record Event(String taskId,long seq,int attempt,int v,String type,String message,java.time.Instant at,ModelCall call) {}

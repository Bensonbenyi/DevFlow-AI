/** 只读复核的唯一合法输出，禁止执行工具、派生请求和额外字段。 */
package io.devflow.agent;

import io.devflow.domain.*;
import io.devflow.worker.FileTools;
import java.util.Set;

public record Finding(String status,String note) {
    /** 仅接受显式结论及有限长度的意见，不解析或执行意见中的指令。 */
    public static Finding parse(Action action){
        Failure.require("report".equals(action.name()),"TOOL_DENIED");
        FileTools.fields(action.args(),"status","note");
        String status=action.args().get("status").asString();
        String note=action.args().get("note").asString().strip();
        Failure.require(Set.of("CLEAR","FINDINGS").contains(status)&&!note.isBlank()&&note.length()<=1000,"REVIEW_FAILED");
        Command.safe(note);
        return new Finding(status,note);
    }
}

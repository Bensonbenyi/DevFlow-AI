/** 统一任务接口的错误响应。 */
package io.devflow.http;
import io.devflow.domain.Failure;

import java.time.*;
import java.util.*;
import java.util.concurrent.atomic.*;
import org.springframework.http.*;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.*;

@RestControllerAdvice(assignableTypes={Api.class,ReviewApi.class,EventStream.class})
public class TaskErrors {
    /** 把内部异常转换成不含敏感细节的错误响应。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String,String>> error(Exception e){
        Failure f;
        if(e instanceof Failure failure) f=failure;
        else if(e instanceof ServerWebInputException) f=new Failure("INVALID_INPUT");
        else {
            // 仅输出异常类型，异常正文、堆栈和请求内容可能包含连接参数或模型会话。
            var root=org.springframework.core.NestedExceptionUtils.getMostSpecificCause(e);
            boolean unavailable=e instanceof org.springframework.dao.DataAccessResourceFailureException
                || e instanceof org.springframework.dao.TransientDataAccessException
                || e instanceof org.springframework.transaction.CannotCreateTransactionException
                || root instanceof java.io.IOException || root instanceof java.util.concurrent.TimeoutException;
            f=unavailable?new Failure(503,"UNAVAILABLE"):new Failure(500,"INTERNAL_ERROR");
            org.slf4j.LoggerFactory.getLogger(Api.class).error("请求失败 code={} type={} cause={}",
                f.getMessage(),e.getClass().getName(),root.getClass().getName());
        }
        String message=switch(f.getMessage()){
            case "AGENT_UNVERIFIED" -> "未配置已验证的 Codex 镜像和独立密钥";
            case "AGENT_DISABLED" -> "Codex 未启用，请刷新可选列表";
            case "EXPIRED" -> "任务产物已过期，不能下载或复制重做";
            case "MAINTENANCE" -> "维护期间暂停提交和重做";
            case "BASE_UNAVAILABLE" -> "原始提交不可用，无法复制重做";
            case "INVALID_SOURCE" -> "请沿用原任务的仓库、分支和范围，并使用新请求号";
            case "FORBIDDEN" -> "无权访问此任务";
            case "INVALID_TITLE" -> "标题须为 1 到 80 字";
            case "INVALID_PAGE" -> "页码从 1 开始，每页可显示 1 到 100 条任务";
            case "REQUEST_CONFLICT" -> "该请求号已用于其他任务内容";
            case "FETCH_FAILED" -> "无法读取指定仓库或分支";
            case "KEY_REQUIRED" -> "请配置 ZHIPU_API_KEY 后重启服务";
            case "STATE_CONFLICT" -> "任务状态已变化，请刷新";
            case "INVALID_REVIEW" -> "驳回时请填写原因，最多 1000 字";
            case "NOT_FOUND" -> "未找到任务";
            case "INTERNAL_ERROR" -> "服务内部错误，请查看服务端日志";
            case "UNAVAILABLE" -> "服务暂时不可用";
            default -> "请求未完成，请检查输入与配置";
        };
        return ResponseEntity.status(f.status).body(Map.of("code",f.getMessage(),"message",message));
    }
}

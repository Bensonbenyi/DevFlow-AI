# I01 升级样本与 API v1

## 真实智谱调用

业务库 [任务 #1](m01-task.json) 于 2026-12-19 03:11 UTC 在版本 A 上调用智谱。三轮响应报告的模型均为 `glm-5.3-flash`，思考开启。[脱敏事件](m01.sse) 记录 read_file、replace_text 和 finish。下载的 [M01 补丁](m01.patch) 为 386 字节，SHA-256 为 `6abe33cc5c843f965390bfbca2e00ff680349ff0f8b61ff73ee625cca1ec3672`。按下方步骤验证时使用 m01.patch。重启后任务仍为 ACCEPTED，补丁摘要相同。

## 测试替身

下表来自独立测试库，模型响应由替身生成。表中任务的模型字段为协议目标值。真实任务和测试均不保存原始模型会话。

| 任务 | 来源 | 结果 | 证据 |
| --- | --- | --- | --- |
| 13 | 本地仓库 | 通过 | [事件流](13.sse) |
| 14 | 本机裸仓库模拟远端 | 驳回，意见为 needs revision | [事件流](14.sse) |
| 19 | 本地仓库 | 待验收 | [事件流](19.sse) |
| 20 | 测试库构造的运行中遗留记录 | JAR 启动恢复为 FAILED / INTERRUPTED | [事件流](20.sse) |
| 29 | 真实 GitHub HTTPS | 公开 README 经替身修改，待验收 | [抓取与补丁证据](public-git.json) |

[历史任务及摘要](cases.json) 保留了前四条记录。13、14、19 共享 [统一补丁](greeting.patch)，20 无补丁。测试库中的任务号与业务库彼此独立。

## 升级验证

1. 从 [Git bundle](greeting.bundle) 克隆 main，核对 A 为 `833863724c13f70be781df658b2431a74435b307`、B 为 `caaaf2fd862ff1bd753a0191446af147a3828fec`。A 和 B 均有独立验证类，B 多一行版本注释。按[项目说明](../../../README.md)手工验证补丁。
2. 在历史数据库的独立副本上迁移，逐项比较任务号、基准、事件序号与载荷、下载文件的 SHA-256 和验收意见。新库的自增编号可能不同。升级失败应保留旧副本。
3. 用 [首版请求](request.json) 验证缺省 Agent 及单文件范围。该请求可重放已有记录。首次提交会触发当前部署配置的模型，离线回归请使用 FlowIT。

## 接口

所有路径加 `/api/v1` 前缀。写请求使用 JSON，Origin 需与 Host 对应。时间使用 UTC，任务号为字符串，调用者身份固定为 local。

| 操作 | 成功结果 |
| --- | --- |
| GET /options | v、user、repositories、agent、model、thinking、configured，不回传路径和凭据 |
| POST /tasks | [输入](request.json)，可选 agent 仅支持 builtin。新建 201，相同请求重放 200，异参或忙时 409 |
| GET /tasks/{id} | [详情结构](cases.json) 中的 task 对象，actions 给出 download 和 review 权限 |
| GET /tasks/{id}/events | SSE 类型 status、phase、log，按 Last-Event-ID 补发，空闲 15 秒心跳。end 后断开 |
| GET /tasks/{id}/diff | 文本补丁，增加 `?download=true` 下载附件。无补丁返回 404 |
| POST /tasks/{id}/review | `{"decision":"ACCEPT","comment":""}` 或 `{"decision":"REJECT","comment":"缺少边界处理"}`。重复操作返回 409 |

错误示例为 `{"code":"BUSY","message":"已有任务执行中，请稍后重试"}`。输入错误返回 400，仓库越权或跨域写入返回 403，记录不存在返回 404，数据库不可用或缺少密钥返回 503，未预期内部异常返回 500。

## V2 迁移后的调用记录

任务说明为 1～4,000 字，验收条件为 1～1,000 字，按浏览器和 Java 的 UTF-16 长度校验。验收意见仍独立限制为 1,000 字。

V1 迁移建立任务、事件、补丁和执行名额，已发布的 SQL 保持原校验值。V2 为 task_events 增加可空列。tasks.model 始终表示请求目标，事件中的 reported_model 表示实际返回标识。旧记录没有结构化数据，继续按原文回放，不从字符串推断用量。

新 SSE 日志包含可选的 `call` 对象，字段为 step、outcome、reportedModel、totalTokens、tool、elapsedMs。每轮先写 STARTED，再写 OK、NO_MATCH 或失败码。次数按 STARTED 统计，表示平台发起的尝试。中断可能没有对应结果。用量未知时保留空值，不能据此推断账单。以下查询仅汇总有结构化记录的任务。

```sql
-- 按执行代次统计发起次数、提供用量的轮数和已知 token 总数。
select task_id, attempt,
       count(*) filter (where call_outcome = 'STARTED') as calls,
       count(total_tokens) as measured_calls,
       sum(total_tokens) as known_tokens
from task_events
where call_step is not null
group by task_id, attempt;
```

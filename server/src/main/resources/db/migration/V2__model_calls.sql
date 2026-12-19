-- 为 V1 任务事件追加逐轮模型调用信息。旧事件保留原文和空字段，不推测历史用量。
comment on column tasks.model is '请求的模型标识，实际响应标识按轮保存在 task_events.reported_model';
alter table task_events
    add column call_step integer check (call_step > 0),
    add column call_outcome text,
    add column reported_model text,
    add column total_tokens integer check (total_tokens >= 0),
    add column tool_name text,
    add column elapsed_ms bigint check (elapsed_ms >= 0),
    add constraint call_record_complete check ((call_step is null) = (call_outcome is null));

-- 每个任务代次的每轮最多有一条开始和一条结果。中断可能只留下开始记录。
create unique index task_call_once on task_events(task_id, attempt, call_step, (call_outcome = 'STARTED'))
    where call_step is not null;
comment on column task_events.call_step is '同一任务代次内从 1 开始的模型调用序号';
comment on column task_events.total_tokens is '本轮服务端报告的总 token 数，未知时为 NULL';

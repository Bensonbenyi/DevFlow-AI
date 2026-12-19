-- 以任务行为并发写入的锁，按脱敏后的 UTF-8 字节累计日志。旧事件保持原样。
alter table tasks
    add column log_bytes integer not null default 0 check (log_bytes between 0 and 2097152),
    add column log_truncated boolean not null default false;

update tasks t set log_bytes=least(history.bytes,2097152), log_truncated=history.bytes>2097152
from (select task_id,sum(octet_length(message)) as bytes from task_events
      where type='log' group by task_id) history
where t.id=history.task_id;

-- 在原任务表上增加持久队列，保留历史请求、代次、事件和验收结果。
alter table tasks
  add column title text,
  add column queued_at timestamptz,
  add column started_at timestamptz,
  add column finished_at timestamptz,
  drop constraint tasks_status_check,
  drop constraint tasks_attempt_check;

-- I01 创建即执行，优先从结算事件恢复释放时间，避免把人工验收计入执行耗时。
update tasks t set title=left(description,80), queued_at=created_at, started_at=created_at,
  finished_at=(select min(at) from task_events where task_id=t.id and type='status'
               and (message='PENDING_REVIEW' or message like 'FAILED%'));

alter table tasks
  alter column title set not null,
  add check (char_length(title) between 1 and 80),
  alter column queued_at set not null,
  alter column queued_at set default clock_timestamp(),
  alter column status set default 'QUEUED',
  alter column phase set default 'QUEUED',
  alter column attempt set default 0,
  add check (status in ('QUEUED','RUNNING','STOPPING','FAILED','PENDING_REVIEW','ACCEPTED','REJECTED')),
  add check (case when status='QUEUED' then attempt=0 and started_at is null
                  else attempt>0 and started_at is not null end);

create index tasks_queue on tasks(queued_at,id) where status='QUEUED';
create index tasks_history on tasks(creator_id,id desc);

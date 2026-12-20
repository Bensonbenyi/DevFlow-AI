-- 同一入队事务记录下一执行代次，已发送但没有被领取的队首允许再次通知。
create table dispatch_outbox (
    task_id bigint primary key references tasks(id),
    attempt integer not null check (attempt>0),
    sent_at timestamptz
);
insert into dispatch_outbox(task_id,attempt) select id,attempt+1 from tasks where status='QUEUED';
grant select,insert,update(sent_at) on dispatch_outbox to flow_app;

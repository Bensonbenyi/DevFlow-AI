-- 排队取消保留零代次，已经启动的任务必须保留启动时间。
alter table tasks drop constraint tasks_status_check, drop constraint tasks_check2,
 add check(status in ('QUEUED','RUNNING','STOPPING','FAILED','PENDING_REVIEW','ACCEPTED','REJECTED','CANCELED')),
 add constraint tasks_execution check(
 (status in ('QUEUED','CANCELED') and attempt=0 and started_at is null)
 or (status<>'QUEUED' and attempt>0 and started_at is not null));

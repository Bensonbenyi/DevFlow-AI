-- 来源关系只指向旧任务，审计只允许应用追加和查询。
alter table tasks add column source_task_id bigint references tasks(id);
create index tasks_source on tasks(source_task_id);
create table audit_logs(
 id bigint generated always as identity primary key,
 at timestamptz not null default clock_timestamp(),
 actor text not null, action text not null, result text not null,
 task_id bigint, source_id bigint, target_user text, reason text
);
create index audit_task on audit_logs(task_id,at desc);
create index audit_source on audit_logs(source_id,at desc);
create index audit_actor on audit_logs(actor,at desc);
create index audit_time on audit_logs(at desc);
grant select,insert on audit_logs to flow_app;
grant usage on sequence audit_logs_id_seq to flow_app;

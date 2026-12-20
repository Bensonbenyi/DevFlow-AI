-- 远程租约固定代次、执行节点和随机租约号。过期不自动释放全局名额。
create table execution_leases (
    task_id bigint not null references tasks(id),
    attempt integer not null,
    node text not null,
    lease uuid not null unique,
    expires_at timestamptz not null,
    stopped_at timestamptz,
    primary key(task_id,attempt)
);
grant select,insert,update(expires_at,stopped_at) on execution_leases to flow_app;

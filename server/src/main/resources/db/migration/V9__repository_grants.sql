-- 普通成员按仓库显式获权，升级时不自动开放历史数据。
create table repository_grants(
 user_id text references users(id),
 repo_id text not null,
 primary key(user_id,repo_id)
);
grant select,insert,delete on repository_grants to flow_app;

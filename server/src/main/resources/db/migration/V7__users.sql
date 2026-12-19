-- 账号以稳定 ID 关联任务，停用时递增会话版本，历史 local 不对应任何账号。
create table users(
 id text primary key check(id <> 'local'),
 username text unique not null,
 password_hash text not null,
 admin boolean not null default false,
 enabled boolean not null default true,
 epoch bigint not null default 0
);
grant select, insert, update(enabled,epoch) on users to flow_app;

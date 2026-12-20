-- 终态过期后只保留补丁摘要、验收结论和清理状态，Git 回收可独立重试。
alter table tasks add column expired_at timestamptz,
    add column expired_digest text, add column ref_checked boolean not null default false;
create index tasks_expiry_due on tasks ((coalesce(reviewed_at,finished_at)),id)
    where expired_at is null and status in ('ACCEPTED','REJECTED','FAILED','CANCELED');
create index tasks_ref_pending on tasks(id) where expired_at is not null and not ref_checked;

-- 限定删除范围，运行角色不获得对事件、补丁或审计表的通用删除权限。
create function expire_task(target bigint, cutoff timestamptz, recorded timestamptz)
returns boolean language plpgsql security definer set search_path=pg_catalog,public as $$
begin
    update public.tasks set expired_at=recorded,version=version+1,
        expired_digest=(select digest from public.task_artifacts where task_id=target)
    where id=target and expired_at is null and status in ('ACCEPTED','REJECTED','FAILED','CANCELED')
        and coalesce(reviewed_at,finished_at)<=cutoff;
    if not found then return false; end if;
    delete from public.task_events where task_id=target and type='log';
    delete from public.task_artifacts where task_id=target;
    insert into public.audit_logs(at,actor,action,result,task_id) values(recorded,'SYSTEM','EXPIRE','OK',target);
    return true;
end
$$;

-- 分批清除超期审计，避免长事务占满小连接池。
create function expire_audits(cutoff timestamptz)
returns void language sql security definer set search_path=pg_catalog,public as $$
    delete from public.audit_logs where id in
        (select id from public.audit_logs where at<=cutoff order by at,id limit 500);
$$;
revoke all on function expire_task(bigint,timestamptz,timestamptz),expire_audits(timestamptz) from public;
grant execute on function expire_task(bigint,timestamptz,timestamptz),expire_audits(timestamptz) to flow_app;

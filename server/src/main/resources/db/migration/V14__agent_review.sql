-- 选定的只读审查者属于请求内容，审查记录与唯一补丁同事务保存、到期共同清理。
alter table tasks add column review_agent text check(review_agent in ('builtin','codex'));
alter table task_artifacts add column agent_review jsonb
    check(agent_review is null or (agent_review->>'digest'=digest and agent_review ? 'digest'));

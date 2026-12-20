-- 只扩展索引，加速备份时按仓库和版本核对保护引用，旧版仍可直接读写。
create index tasks_protected_version on tasks(repo_id,sha);

-- 历史任务保留原文件范围，目录任务不能同时指定文件。
alter table tasks alter column file drop not null,
    add column scope text not null default 'file',
    add constraint task_scope check ((scope='file' and file is not null) or (scope='directory' and file is null));
-- 保存每个路径的变更类型和增删行数。历史补丁仍可通过原接口读取。
alter table task_artifacts add column file_stats jsonb;

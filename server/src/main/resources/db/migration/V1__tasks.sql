create table tasks (
 id bigint generated always as identity primary key,
 creator_id text not null default 'local', request_id text not null,
 repo_id text not null, source text not null check(source in ('LOCAL','REMOTE')),
 branch text not null, sha text not null check(sha ~ '^[0-9a-f]{40}$'),
 file text not null, description text not null, acceptance_criteria text not null,
 agent text not null default 'builtin', model text not null default 'glm-5.3-flash',
 status text not null default 'RUNNING' check(status in ('RUNNING','STOPPING','FAILED','PENDING_REVIEW','ACCEPTED','REJECTED')),
 phase text not null default 'PREPARE', attempt int not null default 1 check(attempt>0),
 version bigint not null default 0, seq bigint not null default 0,
 created_at timestamptz not null default now(), updated_at timestamptz not null default now(),
 reason text, reviewer text, comment varchar(1000), reviewed_at timestamptz,
 unique(creator_id,request_id), unique(id,attempt),
 check((status in ('ACCEPTED','REJECTED')) = (reviewer is not null and reviewed_at is not null)),
 check(status <> 'REJECTED' or coalesce(comment,'') ~ '[^[:space:]]')
);
create table task_events (
 task_id bigint, seq bigint check(seq>0), attempt int not null, v int not null default 1,
 type text not null, message text not null, at timestamptz not null default clock_timestamp(),
 primary key(task_id,seq), foreign key(task_id) references tasks(id)
);
create table task_artifacts (
 task_id bigint primary key references tasks(id), patch text not null check(octet_length(patch) between 1 and 1048576),
 bytes int not null, digest text not null, created_at timestamptz not null default now()
);
create table execution_slots (
 id int primary key check(id=1), task_id bigint, attempt int,
 foreign key(task_id,attempt) references tasks(id,attempt) match full
);
insert into execution_slots(id) values(1);
grant select,insert,update on tasks,execution_slots to flow_app;
grant select,insert on task_events,task_artifacts to flow_app;
grant usage on sequence tasks_id_seq to flow_app;

# 离线备份和隔离恢复小型 DevFlow 库。只导出受保护引用对应的 Git 对象，不复制配置、凭据或钩子。
import argparse
import datetime
import hashlib
import io
import json
import os
from pathlib import Path
import re
import subprocess
import time
import zipfile
from cryptography.hazmat.primitives.ciphers.aead import AESGCM

MAGIC = b"DevFlow-v1\n"
TABLES = ("tasks", "task_events", "task_artifacts", "users", "audit_logs",
          "repository_grants", "execution_slots", "flyway_schema_history")

# 参数数组直接交给子进程，不向日志打印数据或命令行。
def run(*args, data=b"", cwd=None):
    return subprocess.run(args, cwd=cwd, input=data, stdout=subprocess.PIPE,
                          check=True, timeout=180).stdout

# 使用指定容器自带的 PostgreSQL 工具，避免客户端版本漂移。
def postgres(cfg, tool, *args, data=b""):
    return run("docker", "exec", "-i", cfg.container, tool, "-U", "flow_migrate",
               "-d", cfg.database, *args, data=data)

# 强制 SQL 错误立即终止，固定时区便于恢复后核对时间戳。
def query(cfg, sql):
    return postgres(cfg, "psql", "-XqAt", "-v", "ON_ERROR_STOP=1",
                    data=("set timezone='UTC';"+sql).encode()).decode().strip()

# 离线模型要求应用已停机、无其他会话、执行和停止记录均已排空，允许留有队列。
def offline(cfg):
    if query(cfg, """select exists(select from pg_stat_activity where datname=current_database()
            and pid<>pg_backend_pid() and backend_type='client backend')
            or exists(select from execution_slots where task_id is not null)
            or exists(select from tasks where status in ('RUNNING','STOPPING'))""") != "f":
        raise RuntimeError("请先暂停提交和调度，排空运行任务并停机")

# 对整表按确定顺序计算摘要，包括事件、补丁正文、验收意见、账号、授权和审计。
def snapshot(cfg):
    result = {}
    # 兼容旧版备份，只对已经迁移的扩展表增加完整性校验。
    extras = ("dispatch_outbox", "execution_leases")
    for table in TABLES + tuple(t for t in extras if query(cfg, f"select to_regclass('public.{t}')")):
        sql = f"""select count(*),encode(sha256(convert_to(coalesce(string_agg(d,'' order by d),''),'UTF8')),'hex')
                  from (select encode(sha256(convert_to(to_jsonb(t)::text,'UTF8')),'hex') d from {table} t) s"""
        result[table] = query(cfg, sql)
    return result

# 从数据库读取仍应可用的基准版本，拒绝越界路径和非提交对象名。
def required(cfg):
    rows = query(cfg, """select distinct repo_id,sha from tasks t
        where to_jsonb(t)->>'expired_at' is null order by 1,2""")
    repos = {}
    for row in rows.splitlines():
        repo, sha = row.split("|")
        if not re.fullmatch(r"[a-zA-Z0-9_-]+", repo) or not re.fullmatch("[a-f0-9]{40}", sha):
            raise ValueError("仓库或提交不合法")
        repos.setdefault(repo, []).append(sha)
    return repos

# 只从受控目录读取本地对象，禁止通过部分克隆自动访问网络。
def git(repo, *args, data=b""):
    return run("git", "-c", "protocol.allow=never", "-c", "core.hooksPath="+os.devnull,
               *args, cwd=repo, data=data)

# 逐项确认保护引用确实指向该提交，避免以分支头替代。
def verify_ref(folder, sha):
    actual = git(folder, "rev-parse", "--verify", f"refs/keep/{sha}^{{commit}}")
    if actual.decode().strip() != sha:
        raise RuntimeError("受保护提交缺失")

# 同批保存逻辑备份与 Git 包，前后校验数据库未发生变化。只将认证加密后的内容写入目标文件。
def backup(cfg, key):
    marker=cfg.cache.parent/".backup"
    marker.touch(exist_ok=False)
    try:
        return capture(cfg,key)
    finally:
        marker.unlink()

# 在排他备份窗口内采集源库与快照。
def capture(cfg,key):
    offline(cfg)
    manifest = dict(utc=datetime.datetime.now(datetime.timezone.utc).isoformat(), api=1, event=1,
                    worker=1, tables=snapshot(cfg), repos=required(cfg), files={})
    contents = {"db.dump": postgres(cfg, "pg_dump", "-Fc")}
    for repo, commits in manifest["repos"].items():
        folder = cfg.cache / repo
        for sha in commits:
            verify_ref(folder, sha)
        revisions = ("\n".join(commits)+"\n").encode()
        contents[repo+".pack"] = git(folder, "pack-objects", "--stdout", "--revs", data=revisions)
        if (folder/"shallow").exists():
            boundary = (folder/"shallow").read_bytes()
            if not all(re.fullmatch(b"[a-f0-9]{40}", line) for line in boundary.splitlines()):
                raise ValueError("浅克隆边界无效")
            contents[repo+".shallow"] = boundary
    offline(cfg)
    if manifest["tables"] != snapshot(cfg):
        raise RuntimeError("备份期间数据库发生变化")
    buffer = io.BytesIO()
    with zipfile.ZipFile(buffer, "w") as archive:
        for name, payload in contents.items():
            archive.writestr(name, payload)
            manifest["files"][name] = hashlib.sha256(payload).hexdigest()
        archive.writestr("manifest.json", json.dumps(manifest))
    nonce = os.urandom(12)
    encrypted = AESGCM(key).encrypt(nonce, buffer.getvalue(), MAGIC)
    with cfg.file.open("xb") as out:
        out.write(MAGIC+nonce+encrypted)
    return manifest

# 验证密文及清单后创建全新演练库和空缓存，恢复失败时保留现场，绝不覆盖现有数据库。
def restore(cfg, key):
    payload = cfg.file.read_bytes()
    if not payload.startswith(MAGIC) or not re.fullmatch("restore_[a-z0-9_]{1,48}", cfg.database):
        raise ValueError("仅允许恢复到全新 restore_ 演练库")
    n = len(MAGIC)
    plain = AESGCM(key).decrypt(payload[n:n+12], payload[n+12:], MAGIC)
    with zipfile.ZipFile(io.BytesIO(plain)) as archive:
        manifest = json.loads(archive.read("manifest.json"))
        if any(manifest[k]!=1 for k in ("api","event","worker")):
            raise ValueError("协议不兼容")
        for name, digest in manifest["files"].items():
            if hashlib.sha256(archive.read(name)).hexdigest()!=digest:
                raise ValueError("清单不一致")
        cfg.cache.mkdir(parents=True, exist_ok=False)
        marker=cfg.cache.parent/".backup"
        marker.touch(exist_ok=False)
        run("docker","exec",cfg.container,"createdb","-U","postgres","-O","flow_migrate",cfg.database)
        postgres(cfg, "pg_restore", "--exit-on-error", "--single-transaction", data=archive.read("db.dump"))
        offline(cfg)
        repos = required(cfg)
        if repos!=manifest["repos"] or snapshot(cfg)!=manifest["tables"]:
            raise ValueError("还原数据与清单不符")
        for repo, commits in repos.items():
            folder = cfg.cache / repo
            folder.mkdir()
            git(folder, "init", "--bare", "--template=")
            if repo+".shallow" in manifest["files"]:
                (folder/"shallow").write_bytes(archive.read(repo+".shallow"))
            git(folder, "index-pack", "--stdin", data=archive.read(repo+".pack"))
            for sha in commits:
                git(folder,"update-ref","refs/keep/"+sha,sha)
                verify_ref(folder,sha)
            git(folder,"fsck","--full","--no-dangling")
        marker.unlink()
    return manifest

# 从独立密钥文件读取随机密钥，校验 PostgreSQL 版本并输出无敏感信息的演练摘要。
def main():
    parser=argparse.ArgumentParser()
    parser.add_argument("action",choices=["backup","restore"])
    for arg in ("database","container","cache","file","key"):
        parser.add_argument("--"+arg,required=True,type=Path if arg in ("cache","file","key") else str)
    cfg=parser.parse_args()
    if not re.fullmatch("[a-z][a-z0-9_]{0,62}",cfg.database) or not re.fullmatch("[a-zA-Z0-9][a-zA-Z0-9_.-]*",cfg.container):
        raise ValueError("数据库名称或容器名称不合法")
    for tool in ("pg_dump","pg_restore"):
        if b" 17.12" not in run("docker","exec",cfg.container,tool,"--version"):
            raise ValueError("要求 PostgreSQL 17.12")
    start=time.monotonic()
    key=cfg.key.read_bytes()
    if len(key)!=32:raise ValueError("需要 32 字节随机密钥")
    result=(backup if cfg.action=="backup" else restore)(cfg,key)
    print(cfg.action,result["utc"],cfg.file.stat().st_size,"bytes",round(time.monotonic()-start,2),"s",
          sum(map(len,result["repos"].values())),"refs")

if __name__=="__main__":
    main()

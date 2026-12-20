# 在随机命名的独立样例库执行备份、还原、发布失败、旧版验收和重新升级。
import argparse
import contextlib
import shutil
import hashlib
import http.client
import json
import os
from pathlib import Path
import re
import secrets
import subprocess
import sys
import time
import uuid
from cryptography.exceptions import InvalidTag
from recovery import backup, restore, query, run, git

# 每轮限制为全新的样例目录和数据库。凭据来自脚本的进程环境。
tag = uuid.uuid4().hex[:12]
container = os.environ.get("DEVFLOW_TEST_CONTAINER", "devflow-ai-db-1")
password = secrets.token_hex(20)
root = Path.cwd()
jar = root/"server/target/devflow-1.0.0.jar"

# 每次使用不同进程启动正式 JAR，仅使用隔离的测试库和实例。
@contextlib.contextmanager
def app(release, cfg, image, mode="", fail=False):
    env={k:v for k,v in os.environ.items() if k in
         ("PATH","Path","HOME","USERPROFILE","JAVA_HOME","SYSTEMROOT","WINDIR","TEMP","TMP","COMSPEC","PATHEXT","DB_PASSWORD")}
    env.update(DEVFLOW_ADMIN_PASSWORD=password,DEVFLOW_WORKER_IMAGE=image,
               ZHIPU_API_KEY="fixture" if mode=="pause" else "")
    args=["java","-Xmx320m","-XX:ActiveProcessorCount=2","-jar",str(release),"--server.port=0",
          "--devflow.instance=recovery-"+tag,"--devflow.home="+str(cfg.cache.parent),
          "--spring.r2dbc.url=r2dbc:postgresql://127.0.0.1:55437/"+cfg.database]
    if mode=="pause":args.append("--devflow.pause-scheduling=true")
    if mode=="freeze":args.append("--devflow.maintenance=true")
    logfile=cfg.cache.parent/(uuid.uuid4().hex+".log")
    with logfile.open("wb") as out:
        process=subprocess.Popen(args,env=env,stdout=out,stderr=subprocess.STDOUT)
        try:
            for _ in range(100):
                text=logfile.read_text(errors="replace")
                if process.poll() is not None:
                    if fail and process.returncode and "WORKER_IMAGE_UNAVAILABLE" in text:
                        yield None
                        return
                    raise RuntimeError("演练应用启动失败")
                port=re.search(r"Netty started on port (\d+)",text)
                if port and "Started App" in text:
                    if fail:raise RuntimeError("故障注入未生效")
                    time.sleep(1.5)
                    yield Client(int(port[1]))
                    return
                time.sleep(.3)
            raise TimeoutError("应用超时")
        finally:
            if process.poll() is None:
                process.terminate()
                process.wait(20)

class Client:
    # 使用真实管理会话检查新旧版 API。
    def __init__(self,port):
        self.port=port
        self.cookie=""
        self.admin=self.request("/login",dict(username="admin",password=password))["id"]

    # 每次写入获取新 CSRF 令牌，失败时只记录接口和状态。
    def request(self,path,data=None,status=200):
        headers={"Origin":f"http://127.0.0.1:{self.port}","Content-Type":"application/json"}
        if data is not None:headers["X-CSRF-TOKEN"]=self.request("/csrf")["token"]
        if self.cookie:headers["Cookie"]=self.cookie
        conn=http.client.HTTPConnection("127.0.0.1",self.port,timeout=15)
        conn.request("GET" if data is None else "POST","/api/v1"+path,None if data is None else json.dumps(data),headers)
        resp=conn.getresponse()
        if resp.status!=status:raise RuntimeError((path,resp.status,status))
        cookie=resp.getheader("Set-Cookie")
        if cookie:self.cookie=cookie.split(";")[0]
        body=resp.read()
        conn.close()
        return json.loads(body) if "json" in resp.getheader("Content-Type","") else body

# 离线迁移，先建上个版本的库，再在恢复库上执行兼容升级。
def migrate(cfg,target):
    env=dict(os.environ,FLYWAY_USER="flow_migrate",FLYWAY_PASSWORD=os.environ["DB_MIG"])
    subprocess.run([str(root/("mvnw.cmd" if os.name=="nt" else "mvnw")),"-B","-ntp","-f","server/pom.xml",
                    "flyway:migrate","flyway:validate","-Dflyway.target="+target,
                    "-Dflyway.url=jdbc:postgresql://127.0.0.1:55437/"+cfg.database],env=env,check=True)

# 生成三份不同结论及一个排队任务，所有补丁均来自同一条可验证的提交。
def seed(cfg,admin):
    work=cfg.cache.parent/"source"
    run("git","clone","-q","-b","main","docs/samples/i01/greeting.bundle",str(work))
    sha=git(work,"rev-parse","HEAD").decode().strip()
    folder=cfg.cache/"greeting-demo"
    folder.mkdir(parents=True)
    git(folder,"init","--bare","--template=")
    run("git","fetch","--depth=1",str(work),"main:refs/keep/"+sha,cwd=folder)
    file=work/"Greeting.java"
    file.write_bytes(file.read_bytes().replace(b"Hello",b"Welcome"))
    patch=git(work,"diff","--","Greeting.java")
    run("git","checkout","--","Greeting.java",cwd=work)
    run("git","switch","--detach","B",cwd=work)
    run("git","branch","-f","main","B",cwd=work)
    assert git(work,"rev-parse","main").decode().strip()!=sha
    query(cfg,f"""
        insert into users(id,username,password_hash,admin) values('sample','member','disabled',false);
        insert into repository_grants values('sample','greeting-demo');
        insert into audit_logs(actor,action,result,target_user) values('admin','GRANT:greeting-demo','OK','member');
        insert into tasks(creator_id,request_id,title,repo_id,source,branch,sha,file,description,acceptance_criteria,
            status,phase,attempt,seq,started_at,finished_at,reviewer,comment,reviewed_at)
        select '{admin}','req'||n,'sample','greeting-demo','LOCAL','main','{sha}','Greeting.java','sample','check',
            (array['ACCEPTED','REJECTED','PENDING_REVIEW','QUEUED'])[n],
            case when n=4 then 'QUEUED' else 'DONE' end,(n<>4)::int,1,
            case when n<>4 then now() end,case when n<>4 then now() end,
            case when n<=2 then 'admin' end,case when n<=2 then 'review' end,case when n<=2 then now() end
        from generate_series(1,4)n;
        insert into task_events(task_id,seq,attempt,type,message) select id,1,attempt,'status',status from tasks;
        insert into task_artifacts(task_id,patch,bytes,digest)
            select id,convert_from(decode('{patch.hex()}','hex'),'UTF8'),{len(patch)},'{hashlib.sha256(patch).hexdigest()}'
            from tasks where id<4;
    """)
    return sha,patch

# 通过请求重放、事件回放、查看补丁和提交验收验证回退。
def check_release(client,sha,patch):
    assert client.request("/options")["v"]==1
    for i,state in enumerate(("ACCEPTED","REJECTED","PENDING_REVIEW"),1):
        path=f"/tasks/{i}"
        task=client.request(path)
        assert task["status"]==state and task["sha"]==sha
        assert client.request("/tasks",task["input"])["id"]==str(i)
        assert client.request(path+"/diff")==patch
        assert b'"v":1' in client.request(path+"/events")
    client.request("/tasks/3/review",dict(decision="ACCEPT",comment="rollback check"))

# 只清理本次成功创建的随机演练库，不操作任何现有数据库。
def main():
    if not __debug__:raise RuntimeError("禁止关闭演练断言")
    parser=argparse.ArgumentParser()
    parser.add_argument("--previous",required=True,type=Path)
    parser.add_argument("--image",required=True)
    parser.add_argument("--archive",type=Path)
    parser.add_argument("--key",type=Path)
    args=parser.parse_args()
    if bool(args.archive)!=bool(args.key):
        parser.error("保留演练包需要同时指定独立的密钥和归档路径")
    image_id=run("docker","image","inspect","--format","{{.Id}}","--",args.image).decode().strip()
    manifest=args.previous.parent/"manifest.json"
    if manifest.exists():
        expected=json.loads(manifest.read_text(encoding="utf-8-sig"))
        if (expected["worker"]!=image_id or
            expected["jarSha256"].lower()!=hashlib.sha256(args.previous.read_bytes()).hexdigest() or
            any(expected[k]!=1 for k in ("api","event","protocol"))):
            raise ValueError("上版应用、协议或执行镜像与清单不符")
    args.image=image_id
    folder=root/".local"/("recovery-"+tag)
    folder.mkdir()
    sample=argparse.Namespace(database="sample_"+tag,container=container,cache=folder/"cache",file=folder/"sample.enc")
    restored=argparse.Namespace(database="restore_"+tag,container=container,cache=folder/"restored"/"cache",file=sample.file)
    created=[]
    try:
        run("docker","exec",container,"createdb","-U","postgres","-O","flow_migrate",sample.database)
        created.append(sample.database)
        migrate(sample,"9")
        with app(args.previous,sample,args.image) as old:
            admin=old.admin
        sha,patch=seed(sample,admin)
        key=args.key.read_bytes() if args.key else secrets.token_bytes(32)
        if len(key)!=32:raise ValueError("密钥长度应为 32 字节")
        # 缺省只用内存密钥。需要保留演练包时外部提供密钥。
        # 丢失引用时禁止产生不完整的备份。
        cache=sample.cache/"greeting-demo"
        git(cache,"update-ref","-d","refs/keep/"+sha,sha)
        try:
            backup(sample,key)
            raise AssertionError("缺少保护引用仍备份")
        except subprocess.CalledProcessError:
            assert not sample.file.exists()
        git(cache,"update-ref","refs/keep/"+sha,sha)
        start=time.monotonic()
        recorded=backup(sample,key)
        print("backup",recorded["utc"],sample.file.stat().st_size,"bytes",round(time.monotonic()-start,2),"s")
        # 在建库前验证密文认证，拒绝被修改的包。
        raw=sample.file.read_bytes()
        sample.file.write_bytes(raw[:-1]+bytes([raw[-1]^1]))
        try:
            restore(restored,key)
            raise AssertionError("损坏的备份不应通过认证")
        except InvalidTag:
            assert not restored.cache.exists()
        sample.file.write_bytes(raw)
        start=time.monotonic()
        recovered=restore(restored,key)
        assert recovered==recorded
        created.append(restored.database)
        print("restore",round(time.monotonic()-start,2),"s",sha)
        apply=folder/"apply"
        run("git","init","-q",str(apply))
        # 克隆默认不取自定义保护引用，明确按原始 SHA 提取。
        run("git","fetch","--update-shallow",str(restored.cache/"greeting-demo"),"refs/keep/"+sha,cwd=apply)
        git(apply,"checkout","--detach",sha)
        git(apply,"apply","--check","-",data=patch)
        migrate(restored,"latest")
        with app(jar,restored,"missing-"+tag,fail=True):pass
        with app(args.previous,restored,args.image) as old:
            check_release(old,sha,patch)
            for _ in range(40):
                queued=old.request("/tasks/4")
                if queued["status"]=="FAILED":break
                time.sleep(.5)
            assert queued["status"]=="FAILED"
        with app(jar,restored,"devflow-worker:i04","freeze") as new:
            assert new.request("/tasks/3")["status"]=="ACCEPTED"
            new.request("/tasks",new.request("/tasks/1")["input"],503)
        with app(jar,restored,"devflow-worker:i04","pause") as new:
            redo=dict(new.request("/tasks/2")["input"],sourceTaskId="2",requestId="redo")
            result=new.request("/tasks",redo,201)
            assert result["sha"]==sha
            new.request("/tasks/"+result["id"]+"/cancel",{})
            assert query(restored,"select string_agg(attempt::text,',' order by id) from tasks")=="1,1,1,1,0"
        if args.archive:
            with sample.file.open("rb") as source,args.archive.open("xb") as dest:
                shutil.copyfileobj(source,dest)
        print("rollback, event v1, API v1, queue, review, upgrade and redo OK")
    finally:
        for db in created:
            run("docker","exec",container,"dropdb","-U","postgres",db)

if __name__=="__main__":
    main()

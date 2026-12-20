# DevFlow AI · 多人工作台与受控部署

[P04 资源预算与数据保留](docs/P04.md) · [P03 备份恢复与发布回退](docs/P03.md) · [P02 运行指标与故障演练](docs/P02.md) · [P01 受控部署与仓库授权](docs/P01.md) · 升级至 V9 时，普通成员需由管理员逐仓库授权。

在本机选择受信 Git 分支和授权范围，使用内置 Agent 生成统一补丁。任务、事件和验收意见存入 PostgreSQL。应用不会推送或合并补丁。默认不执行仓库程序。可选的 [P05 离线验证和 P06 单文件 Codex 接入](docs/verification-and-codex.md) 均默认关闭。

[五分钟体验](docs/DEMO.md) · [验收证据与限制](docs/I09-results.md) · [迭代记录](docs/iterations.md)

## 可选扩展

升级到 V14 后，以下功能仍默认关闭。按需在启动服务的进程中设置环境变量，配置变更前先排空任务。[演练记录](docs/iterations.md#x01--双实例会话)列出完整参数和回退流程。

| 阶段 | 开启方式 | 运行边界 |
| --- | --- | --- |
| X01 共享会话 | `DEVFLOW_SHAREDSESSION=true` | 共享 Redis、PostgreSQL 与 Git 缓存，各实例必须有唯一 `DEVFLOW_INSTANCE`，所有实例设置相同的 `DEVFLOW_SCHEDULERID` 指向唯一调度者 |
| X02 消息分发 | `DEVFLOW_RABBIT_ENABLED=true` | 先准备队列及独立账号。本地可设置 `DEVFLOW_RABBIT_PASSWORD` 后运行 `scripts/start-rabbit.ps1`。消息仅含任务号和代次 |
| X03 执行节点 | `DEVFLOW_NODES_ENABLED=true` | [配置 HTTPS 服务与租约](docs/iterations.md#x03--独立执行服务)。内置任务可使用远端执行节点，Codex CLI 仍需控制面本地容器 |
| X04 只读子 Agent | `DEVFLOW_SUBAGENT=true` | 内置 Agent 首次完成前复核一次，可把遗漏反馈给主会话 |
| X05 独立审查 | `DEVFLOW_MULTIAGENT=true` | 新建或重做时选择审查者，固定按实现、只读审查和人工验收执行。关闭后历史意见随原补丁保留至到期 |

X04 与 X05 互斥。复核使用原任务的总时限、调用和 Token 预算，额外调用可能计费。审查者会收到验收条件与候选 Diff，发送前需确认内容允许提供给所选模型。内置使用智谱，Codex 使用独立 OpenAI 凭据且仅限单文件。复核输入上限为 128 KiB，超限不会截断后给出结论。独立审查失败会显示原因，人工仍可验收已完整交付的补丁。复核不会自动合并。

接口通过 `GET /api/v1/options` 返回可用的 `reviewers`。创建请求可选 `reviewAgent`，仅接受可用的 `builtin` 或 `codex`，缺省走原流程。相同请求号不能改审查者。JSON 补丁预览中的 `agentReview` 包含摘要、意见、结果与双方版本、时长、调用次数、用量。人工结论仍在任务详情中单独保存。

## 在当前 Windows 开发机使用

1. 打开根目录 `.env`，把自己的密钥填到 `ZHIPU_API_KEY=` 的等号后面。不要加引号或空格，不要将密钥发到聊天或写入示例文件。系统进程环境中已有同名变量时，非空文件值优先。留空仍可查看工作台和历史，内置 Agent 提交按钮停用。
2. 确认 Docker Desktop 使用 Linux 容器并已启动，首次使用或从旧版升级请先按下节运行 setup 和 verify。之后在项目根目录 PowerShell 中执行 `.\scripts\restart.ps1`。它只会重启本脚本管理的本项目实例。请避开执行中的任务，重启会把遗留任务记为中断。
3. 访问 [本机工作台](http://127.0.0.1:8080/)，用管理员 admin 登录。首次部署的随机口令在本机 `.local/admin.env` 等号后，勿提交或分享。进入「团队管理」创建成员并点击「授权 · greeting-demo」，在独立浏览器会话中登录成员账号。使用默认的 `greeting-demo / main / Greeting.java` 和预填要求。**内置任务将文件和要求发送给智谱。选择 Codex 时会发送给 OpenAI。两者均可能产生费用。** 只选择已授权的内容。
4. [任务中心](http://127.0.0.1:8080/#/tasks) 每 5 秒更新执行名额和排队位置。新建任务请填写 1～80 字标题。系统按入队时间和任务号依次执行，排队不计入 5 分钟时限，待验收即释放名额。重启后排队任务继续领取。保存任务号。关闭页面后可以在右上角重新打开，也可用形如 `/#/13` 的链接。下载补丁，按下文验证后再通过或驳回。驳回需要填写原因。执行中可取消，停止和清理完成后才释放名额。
5. 失败、取消或驳回后选择「复制重做」，修改要求并提交。重做会创建新的请求、任务与模型会话，沿用原仓库、范围和 SHA。原提交不可用时阻止重做。管理员进入「团队管理」查询操作审计，可按任务号、操作者及时间过滤。

断线后浏览器按上次收到的事件序号自动补发，整页刷新从头回放。每个任务保留前 2 MiB 脱敏日志，截断后仍显示阶段和结果。待验收时每 5 秒同步一次详情。

首次登录后请保管好 `.local/admin.env`。它只用于首次创建管理员，重新生成文件不会重置数据库中已有的密码。切勿把含账号、口令或密钥的文件加入 Git。

## 新环境搭建和回归

使用 Microsoft OpenJDK 21.0.13.1+2、Git 2.56.1、Node 24.15.0、npm 11.12.1、Docker Desktop 与 PowerShell。构建脚本优先选用本机标准安装位置的 Microsoft JDK 21，其他位置请设置 JAVA_HOME。根目录 Wrapper 下载 Maven 3.9.16。具体版本见 [依赖清单](docs/DEPENDENCIES.md)。

```powershell
.\scripts\setup.ps1
.\scripts\verify.ps1
.\scripts\restart.ps1
```

- setup 首次创建 `.env`、随机本机数据库密码文件 `.local/db.env` 和独立示例仓库，初始化 PostgreSQL 17.12。Compose 端口仅映射到 127.0.0.1 的 55437。Flyway 用 flow_migrate 分别迁移 devflow 和 devflow_test，程序只用 flow_app。再次执行不会重建数据。已有卷必须保留配套的 db.env。升级已有数据库时，先确认无任务执行，执行 setup 迁移到 V14，再启动新版 JAR。
- verify 执行 `npm ci`、`npm run typecheck`、`npm test`、`npm run build`，再执行 Maven clean verify 和依赖树比对。常规集成测试在 devflow_test 写入合成任务，使用本地裸仓库和模拟模型。不要让其他测试实例同时占用该库。
- 可选 Chrome 验收需要已安装的 Chrome。运行 `npm.cmd install --prefix .local/i05 playwright-core@1.66.1 --no-save`，再执行 `$env:I05_BROWSER="1"; .\scripts\verify.ps1`。浏览器通过本机测试代理断网 10 秒，校验原生重连、刷新、验收同步和纯文本日志。完成后使用 `Remove-Item Env:I05_BROWSER` 关闭此选项。
- 远端负载可另运行 `scripts/verify-node-load.ps1`。需要已构建的 JAR、Worker 镜像和上述 Chrome 环境。脚本使用单独的临时库、执行节点 JVM 和替身模型，连续三分钟测试列表与 SSE，最后核验独立审查记录。
- 默认回归包含迁移验收，也可在 setup 后单独运行 `.\scripts\verify-migration.ps1`。脚本为每次运行新建两个随机后缀的临时库，一个从空库安装，另一个先迁移到 V2 并写入已验收的远端任务、事件和补丁，再升级到最新版。MigrationIT 重启服务并验证管理员旧链接与同名成员隔离，脚本比对历史数据后清理临时库。用 `.\scripts\verify-restart.ps1` 可在另一个临时库验证启动恢复。使用真实 I01 副本的[手工步骤](docs/iterations.md#i02-results)仍可单独运行。
- 需要前台调试时可单独使用 `.\scripts\start.ps1`，用 Ctrl+C 停止。默认只运行一个实例，X01 共享部署只允许一个调度者。开发时另起 `cd web; npm.cmd run dev`，通过 Vite 代理访问后端。发布包已包含静态页面，无需 Node 服务。
- 单机预算按 2 核、4 GB、40 GB SSD 设计。脚本启用 2 个 JVM 可见 CPU、128–512 MiB 堆，R2DBC 连接数 1–4，PostgreSQL 限额 512 MiB、共享缓冲 128 MB。构建与演示分开。不要对公网开放，仅允许回环同源访问。
- 私有数据目录 `.local` 包含 Git 缓存、应用运行副本、日志和示例库，勿提交。备份时同时保留数据库与缓存，避免固定提交丢失。升级前 local 任务仅管理员可见。停用再启用后需重新登录，旧会话不会恢复。

### 单任务执行镜像

- `.\scripts\verify.ps1` 自动调用 `.\scripts\build-worker.ps1`。后者也可单独重建本地 `devflow-worker:i04`，需要连接 Microsoft 镜像仓库、Ubuntu 软件源和 Git 源码镜像。首次构建会校验 Git 2.56.1 源码摘要。部署时将镜像和同次构建的 JAR 配套使用。构建和运行默认读取 `application.properties` 中的 `devflow.worker.image`，支持用 `DEVFLOW_WORKER_IMAGE` 指定其他本地标签。控制面启动时检查 Docker 和镜像，并固定解析出的镜像 ID。重建镜像后请在任务排空时重启控制面。
- 本机执行时控制面需要使用 Docker CLI，运行前确认 `docker version` 能连接 Linux 引擎。容器禁网、无宿主目录挂载，仅在内存文件系统中处理固定提交的授权文件。任务结束后先确认容器已删除，再释放名额。引擎不可用时恢复原 Docker 上下文，控制面会重试清理。
- 用 `docker ps -a --filter label=devflow.instance=local` 查询当前实例。多个独立数据库共用引擎时给每套服务设置唯一、重启后不变的 `DEVFLOW_INSTANCE`，限 1～40 位小写字母、数字或连字符。同一业务库仅配置一个负责领取和恢复的实例。实例名非法或镜像不可用时应用启动失败，日志分别提示 `INVALID_INSTANCE` 或 `WORKER_IMAGE_UNAVAILABLE`。
- 超时后并行清理容器和写入停止状态。数据库暂时不可用时每两秒重试，持续重试每分钟记录一次。若日志提示结算中止，请核对数据库名额和任务代次，修复异常后重启恢复。不要手工释放仍有容器的名额。
- 默认回归只使用本地仓库和替身模型。真实 GitHub 临时分支测试会修改远端引用，单独启用的命令与范围见 [I03 验收](docs/iterations.md#i03-results)。

### 多文件任务

1. 在新建页选择 `greeting-demo`，把授权范围切换到“项目目录（多文件）”。自定义 `DEVFLOW_LOCAL` 默认只开放单文件。仅当整个项目都允许发给模型时，在 `.env` 设置 `DEVFLOW_LOCAL_DIRECTORY=true` 后重启。设为 `false` 可关闭演示仓库的目录权限。云端仓库仍仅支持单文件。
2. 示例要求可填写“搜索 hello，读取 Greeting.java，用 replace_text 修复空白用户名。用 create_file 新增独立 GreetingTest.java，在 main 中用 Java 断言覆盖四种输入。保留 Check.java。”单次任务最多调用模型 12 次，不执行仓库命令。
3. 预览中点击文件名可折叠或展开。下载后在独立副本按下文验证，编译时加上 `GreetingTest.java`，另运行 `java -ea GreetingTest`。以实际补丁中的测试类为准。

目录模式以预置仓库根目录为边界，适用于小型 UTF-8 文本项目。基准最多 128 个文件、合计 2 MiB，单文件最多 32 KiB。路径沿用单文件安全规则，额外支持各层 `.gitignore`。遇到其他隐藏路径、链接、子模块、敏感内容或超限文件会拒绝快照。仅排除基准规则忽略的未跟踪文件。补丁最多 1 MiB，整份通过检查后才发布。

`GET /api/v1/options` 的仓库项中 `directory=true` 表示已授权。创建目录任务传 `scope=directory` 并省略 `file`。缺省或 `scope=file` 时必须提供 `file`。使用 `GET /api/v1/tasks/{id}/diff?format=json` 获取统一补丁和逐文件增删统计，原纯文本与下载链接保持可用。

### 队列接口

`GET /api/v1/tasks?page=1&size=10` 返回总容量 capacity、占用数 running、排队数 queued、总数 total 和按任务号倒序的 items。页码从 1 开始，每页 1～100 项。名额全局共享。排队数为全局统计。view=mine、team、review 和 all 分别查看自己的任务、团队活动摘要、可验收任务和有权访问的历史。status、agent 可选，position 只对排队任务有值，跨页计算。

`POST /api/v1/tasks` 新增 title，旧请求省略时从说明取前 80 字。新建返回 201 和 QUEUED，重放相同请求返回 200 和原任务，复用请求号提交不同内容返回 409。详情、事件流、下载和验收沿用原路径。重做传入 sourceTaskId 和新 requestId。写操作携带同源 Origin、SESSION Cookie 及 GET /api/v1/csrf 返回的 X-CSRF-TOKEN，登录成功后重新获取令牌并保留新 Cookie。验收竞争失败返回 409 和已有任务详情。

### 可选云端仓库

本地演示无需云端配置。默认从 `.local/greeting-demo` 取 main 分支。需要改用获准的本地仓库时，可以在 `.env` 设置 `DEVFLOW_LOCAL` 为该仓库的绝对路径。当前本地逻辑 ID 仍为 greeting-demo，仍按 main 分支读取。只读远端由管理员在 `.env` 中设置，不能从网页指定任意 URL。以下为公开连通性示例，运行正式任务前需要确认允许把所选内容交给模型。

```dotenv
DEVFLOW_REMOTE=https://github.com/octocat/Hello-World.git
DEVFLOW_BRANCH=master
```

重启后选择 cloud 并按仓库实际内容修改文件路径与任务（上述示例文件是 README）。HTTPS 可配置 DEVFLOW_ASKPASS 指向受信任的凭据助手程序，程序自行从安全存储读取凭据。SSH 使用 `ssh://git@host/org/repo.git` 和 DEVFLOW_SSH_KEY 指定的只读私钥路径，主机密钥须事先核验并存入 known_hosts。未开放交互认证或重定向，不要将口令放进地址。

仅对上述公开仓库做 HTTPS 只读测试时，可以在 setup 后运行以下命令。它不使用智谱，不改正式配置。

```powershell
. .\scripts\env.ps1
.\mvnw.cmd -f server/pom.xml verify '-DpublicGit=true' '-Dit.test=PublicGitIT'
```

### 独立验证 Greeting 补丁

以下默认使用 [M01 真实智谱补丁](docs/samples/i01/m01.patch)，另保留 [测试替身样本](docs/samples/i01/greeting.patch)。验证真实任务时，把第一行换成实际下载路径，并将 A 换成任务页面展示的基准 SHA。每次使用新副本。确认只修改 Greeting.java 且代码可信后再手工编译。

```powershell
$patch=(Resolve-Path docs/samples/i01/m01.patch).Path
$copy=Join-Path $env:TEMP ("greeting-"+[guid]::NewGuid())
git clone -c core.autocrlf=false -b main .local/greeting-demo $copy
Push-Location $copy
git switch --detach A
git apply --check $patch
if ($LASTEXITCODE -eq 0) { git apply $patch }
git diff
# 人工检查后继续
javac -encoding UTF-8 Greeting.java Check.java
java -ea Check
Pop-Location
```

四个独立断言覆盖 null、空串、纯空格和 Alice。运行结果应为 `4 checks passed`。验收只记录决定，不改源仓库。

[接口与升级样本](docs/samples/i01/README.md) · [开发与验收记录](docs/iterations.md) · [I01 计划](docs/plans/I01-local-mvp.md)

# DevFlow-AI 开发会话记录

[执行计划](plans/README.md) · [技术设计](TECHNICAL.md)

当前进度见 [I09 验收记录](I09-results.md) 与[五分钟演示](DEMO.md)。I01 总验收 M01～M04 已通过。见[真实模型验收](#m01-live)与[工程回归记录](#i01-results)。正式基线为 [PRD v2.3](PRD.md) 和 [技术设计 v2.1](TECHNICAL.md)。从 [I01a](plans/I01a-foundation.md) 开始，目标为 [I06 面试交付](plans/I06-lifecycle.md)。每次会话结束时在下方复制一份模板，写入实际证据，不记录凭据、原始模型会话或内部推理。

## 记录模板

| 记录项 | 填写内容 |
| --- | --- |
| 会话与目标 | 会话编号、日期、阶段号、本次承诺的验收编号 |
| 实际交付 | 可演示路径、主要改动、未完成项 |
| 证据 | 运行环境、命令、退出结果、真实或替身、任务号、证据位置 |
| 验收结果 | 按编号列出通过、失败、未测项和阻塞原因 |
| 运行资源 | 对应阶段实测，记录机器规格与台数、内存和磁盘、最大占位数、P95，未测项明确标注 |
| 开发会话反馈 | 调试与返工、是否发生上下文压缩、实际用量（不可观测时写“未知”） |
| 下一次会话 | 先修复什么、建议保持或调整范围的依据、下一阶段文件、应完成的验收编号 |

## 2026-12-18 · I01 前的选型验证（历史比较，已由下文替代）

更新 [PRD §3](PRD.md)、[当时的技术设计](TECHNICAL.md) 和 [I01 计划](plans/I01-local-mvp.md)。内置模型默认使用智谱 `glm-5.3-flash`，思考始终开启。以下验证使用独立临时工程，未开始产品开发。

| 验证 | 结果 |
| --- | --- |
| Windows 工具链 | 默认 `java` 命中 Java 8。仅在验证进程切换到 Microsoft JDK 21.0.13.1+2，`javac -version` 和 Maven 3.9.16 的 `-v` 均确认使用 Java 21。 |
| 模型协议 | 用 Spring Boot 4.2.1 的 I01 依赖和本机 HTTP 替身，分别测试 JDK HttpClient 与 Spring AI 2.1.1 的 OpenAiChatModel。两者均通过两轮模拟请求，核对智谱路径、模型 ID、强制思考、上下文回传、工具 ID 配对和手动执行。未调用智谱服务。 |
| 依赖对比 | Maven Dependency Plugin 3.11.0 的 `build-classpath` 统计含测试的去重 JAR 数。I01 为 78，单独加入 `spring-ai-openai` 为 114，改为加入 `spring-ai-starter-model-openai` 为 163。两个候选均未纳入项目依赖。 |
| 进度推送 | `javac --release 21` 编译，`java` 分别启动 MVC + Tomcat 和 WebFlux + Reactor Netty。两者均能通过 HTTP 返回事件 1、2，携带 `Last-Event-ID: 1` 时只收到事件 2。未做并发压测或数据库重放验证。 |

以上为基线 v1.1 的实验数据，仅保留选型过程。当前依赖数量和开工顺序以下方记录为准。

## 2026-12-18 · 技术基线 v2.0 与迭代调整

**交付范围**　统一技术设计、产品需求、[版本清单](DEPENDENCIES.md)与[全部执行计划](plans/README.md)。首版使用 Microsoft JDK 21、Vue 3 + TypeScript + Vite、Spring Boot WebFlux、Spring AI、PostgreSQL / R2DBC、本地和云端 Git。`builtin` 默认使用智谱 `glm-5.3-flash`，思考始终开启。新增 [Maven 参考 POM](baseline/pom.xml)、[依赖树校验](baseline/check-tree.mjs)和[前端锁文件](baseline/web/package-lock.json)。

| 独立验证 | 实际结果 |
| --- | --- |
| Microsoft JDK 与依赖 | Windows 下在验证进程选择 Microsoft JDK 21.0.13.1+2 和 Maven 3.9.16。参考工程 `dependency:tree`、`dependency:build-classpath` 六组成功。校验脚本对 I01、I07、P02、X01、X02、All 分别通过 163、172、187、200、195、208 项。故意以 All 对比 I01 时检测到 47 处差异并返回 1 |
| Vue 单文件组件 | 用 Node 24.15.0 / npm 11.12.1 将锁文件复制到独立样例，`npm ci`、`npm run typecheck`、`npm test`（一项响应式状态测试）、`npm run build` 全部通过。TypeScript 7.1.2 与 vue-tsc 3.4.3 不兼容，已锁定通过验证的 6.0.3 |
| PostgreSQL | 本机回环地址启动独立 17.12 测试实例，Flyway 12.11.0 对两张临时表执行 `migrate` 与 `validate` 成功。StepVerifier 验证 R2DBC 更新与事件同时回滚、再次领取成功、重复领取无更新且只有一条事件。测试实例已停止。这不代表业务表结构或并发验收已完成 |
| WebFlux | I01 依赖组合启动 Reactor Netty。HTTP 验证 SSE 依次返回 1、2，带 `Last-Event-ID: 1` 时只返回 2。回放源为替身，未做慢客户端或持续负载验证 |
| Spring AI | 在相同类路径用 `OpenAiChatModel.stream` 和本机 HTTP 替身测试两轮分片工具调用。核对智谱兼容路径、强制思考、上下文回传、参数合并与 ID 配对通过。没有调用真实模型 |
| Git | 2.56.1.windows.1 临时本地仓库读取已提交的版本 A，排除未提交内容，提交 B 后仍可读取固定的 A。另用无凭据 HTTPS 只读抓取公开样例 [octocat/Hello-World](https://github.com/octocat/Hello-World) 的 `master`，解析提交 `7fd1a60b01f91b314f59955a4e4d4e80d8edf11d`，确认 README 为普通文件对象。未推送或修改用户仓库 |
| 镜像 | 已核对 Microsoft Container Registry 与 Docker Hub 镜像清单。Docker CLI 29.10.2、Compose 5.8.1 可用，Docker 引擎未运行，未拉起容器或验证镜像内 JDK |

**下一次会话**　按 [I01a](plans/I01a-foundation.md) 建正式工程、迁移和配置页面。技术验证均使用临时工程，不能抵扣 M01～M04。真实智谱改码、私有仓库鉴权、SSH、端到端任务、容器、性能和升级回退仍待各阶段验收。由于数据库、双来源和 SSE 前移，MVP 拆成三步，I02 只扩展既有存储。模型实际用量未知。

## 2026-12-18 · 实习项目范围与单机预算 v2.1

**范围调整**　服务器每台最多 2 核 4 GB。优先 1 台部署，必要时把 PostgreSQL 分到第 2 台同规格机器。I01a～I06 共 8 步，保留真实模型、双来源 Git、单名额 FIFO、受限容器、SSE、取消恢复和人工验收。多人、受控共享和企业演进按需选做。

**文档交付**　同步需求、技术设计、依赖启用范围及迭代计划，增加[演示流程与实测记录表](DEMO.md)。本轮仅修改文档，未改动框架版本、参考 POM、依赖树或前端锁文件。核对本地链接、表格、阶段顺序及新旧容量指标。未运行产品、容器、真实模型或服务器压测，容量与时延均为待验证目标。

**下一次会话**　按 [I01a](plans/I01a-foundation.md) 建立工程，准备低配启动示例，记录 JAR 与数据库的空闲用量。到 I03 核验容器限制，I06 在实际环境测量资源峰值并完成演示交付。

<a id="i01-results"></a>

## 2026-12-18 至 19 日 · I01a～I01c 本机单文件闭环

**交付**　[启动与验证](../README.md)、[升级样本及 v1 API](samples/i01/README.md)。根目录原先没有 Git 元数据，本次未创建产品提交。示例仓库独立保留 A/B。前端锁文件 SHA-256 为 `842A8B2C23592A4C764F1D8FC505FADF14E7255B8129EB67032D42AC11672889`。本机使用 Microsoft JDK 21、Maven Wrapper 3.9.16、Git for Windows 2.56.1、Node 24.15.0、npm 11.12.1、Docker PostgreSQL 17.12。

| 项目 | 证据和结论 |
| --- | --- |
| I01a | setup 在两个空库首次执行 V1__tasks.sql 成功，校验值 806807966。重复迁移均显示无需迁移。业务与迁移账号分离。WebTestClient 检查配置与脱敏，StepVerifier 注入异常回滚。失联测试对不可达的本机 R2DBC 地址返回 503，不生成工作文件。 |
| 构建与页面 | verify 完成 npm ci、vue-tsc、Vitest、Vite、Maven clean verify 和 163 项依赖树比对。另用 `-DpublicGit=true` 运行公开仓库测试。JAR 在回环端口 8080 提供 Vue 页面，浏览器核对仓库、分支、模型、思考开启与缺少密钥提示。使用现有 Windows 机器及 Maven 缓存，未另装全新操作系统。 |
| M01 待真实验收 | Spring AI 本机 HTTP 替身测试通过分片、思考上下文、工具 ID、缺失结束标志、纯文本、多工具和非法 JSON，取消订阅及虚拟时间超时通过。关闭思考的 JAR 启动返回 1，原因为 THINKING_REQUIRED。手工在 A 的独立副本应用样本补丁，仅变更 Greeting.java，输出 4 checks passed。密钥留空，未向智谱发送请求。 |
| M02 通过 | 测试库 #13 通过，#14 驳回，#19 待验收。空白驳回和重复决定被拒，两个并发决定只成功一次。另启正式 JAR 读取测试库，三份补丁下载后与原摘要一致。临时源中未提交的 dirty 文本保持不变。 |
| M03 通过 | 独立测试库并发同号只建一条，异参与忙时返回 409。越界、空修改、超限、超时依次覆盖 TOOL_DENIED、NO_CHANGES、STEP_LIMIT、TIMEOUT，失败无下载，后续可再提交。#20 是人工构造的遗留运行记录，重启恢复为 INTERRUPTED。按 Last-Event-ID 回放至 end。 |
| M04 通过 | 本地与临时裸仓库在接收后把分支前移至 B，仍按 A 生成一致补丁。删除模拟远端分支后抓取失败，不使用缓存创建新任务。拒绝未知 Agent、任意地址、覆盖思考、跨源写入。HTTPS 与 SSH 都有连接失败测试。获准的真实 GitHub HTTPS 只读测试 #29、#46 固定 `7fd1a60b01f91b314f59955a4e4d4e80d8edf11d`，抓取前后 master 一致，README 补丁 126 字节。使用同一模型替身，未推送。未做私有仓库认证或真实 SSH 联调。 |

**资源**　单台 Windows 开发机，JVM 可见 2 核，堆 128–512 MiB。一次空闲采样的 Java 工作集 228.4 MiB，JAR 129.3 MiB，Docker stats 显示数据库 53.22 / 512 MiB，数据目录 71 MiB（含两个库）。并发执行名额为 1。未在独立 2 核 4 GB 服务器压测，峰值与 P95 未测。

**调试与反馈**　修复 Windows 只读 Git 对象清理、测试上下文启动和 JVM 分配内存不足，限制测试堆并分开执行构建。一次早期集成测试出现 Netty ByteBuf 泄漏警告，后续完整回归未复现，持续负载留待 I05 观察。模型实际用量和会话压缩情况未知。

**下一次**　在根目录 .env 填入 ZHIPU_API_KEY 后重启，使用默认示例执行 M01，记录真实服务返回的模型标识、时间、脱敏动作、任务号和补丁验证结果。完成前保持 I01 待验收，不进入 I02。

<a id="m01-live"></a>

## 2026-12-19 · I01c 真实模型联调与 M01 验收

**验收通过。** 正式 JAR 经 Spring AI 访问智谱，业务库 [任务 #1](samples/i01/m01-task.json) 使用本机 greeting-demo 的 main 分支，基准为 `833863724c13f70be781df658b2431a74435b307`。前一条记录中的密钥等待项已解除。此轮未调用云端仓库，M04 沿用独立的 [GitHub HTTPS 证据](samples/i01/public-git.json)。

| 核验项 | 结果 |
| --- | --- |
| 真实模型 | UTC 03:11:02 接收，03:11:11 进入待验收，耗时约 9.05 秒。[事件](samples/i01/m01.sse) 顺序为读文件、替换、完成，三轮均返回 glm-5.3-flash，thinking=enabled，报告 token 数分别为 374、699、775。未查询实际账单。 |
| 人工检查 | [下载补丁](samples/i01/m01.patch) 仅改 Greeting.java，保留方法签名。判断 null 或 trim 后为空时使用 guest，否则保留原名。检查范围为 M01 指定输入，未扩展到全部 Unicode 空白。 |
| 独立验证 | 从基准 SHA 创建干净副本，执行 git apply --check、git apply、git diff --check、javac -encoding UTF-8 Greeting.java Check.java、java -ea Check。输出 `4 checks passed`，覆盖 null、空串、三个空格与 Alice。源仓库 HEAD 和工作树未变，临时工作区已清理，名额已释放。 |
| 验收与重启 | 03:11:36 UTC 以 local 提交 ACCEPT。重启后状态 ACCEPTED，序号 8，补丁 386 字节，下载前后及数据库 SHA-256 一致。 |
| 回归与反馈 | 修正模型标识记录逻辑，保留流中实际标识，缺失时标为 unreported。新增协议断言。Maven verify 的 5 项单测和 1 项实库集成测试通过，按默认配置跳过已单独通过的 PublicGitIT。依赖树 163 项一致。未重装系统或复测部署峰值。 |

下一阶段为 [I02](plans/I02-durable-queue.md)。本轮只完成 I01 验收。

## 2026-12-19 · I01 代码审查回归

**范围**　验收条件上限改为 1,000，任务说明仍为 4,000。执行与 SSE 回放共用明确的结算状态，STOPPING 仍占名额。工作区关闭等待在途文件操作，关闭后拒绝新写入。错误响应区分服务依赖不可用与内部错误，日志仅记录类型。前端展示中文失败原因和调用轮次。I01a 将本机回归、空闲采样和全新环境复现拆开记录，全新环境仍待验证。

**迁移**　测试库与业务库均从 V1 升级到 V2。保留原 SQL 和校验值 806807966，V2 校验值为 -872132189。新增的[逐轮记录](samples/i01/README.md)与日志在同一行提交，旧事件不回填。重启后业务库 #1 仍为 ACCEPTED，8 条事件可回放，补丁与 M01 留档摘要相同。

**验证**　前端类型检查、2 项 Vitest 和 Vite 构建通过。Maven clean verify 启用 publicGit，8 项单测和 2 项集成测试通过，依赖树 163 项一致。测试库 #71 的第一轮工具被拒，#74 在超时后按 STOPPING、FAILED 顺序收尾，#76 从公开 GitHub 仓库只读抓取并用模型替身生成补丁。正式接口对 1,001 字验收条件返回 400，未发起真实模型调用。模拟缺少默认 JDK 且未设置 JAVA_HOME 时 PATH 保持不变。

**调试反馈**　项目根目录纳入 Git 后，从其子目录执行 git apply 可能跳过补丁却返回成功。独立初始化验证目录，并断言文件确已变化。用测试信号替代延时，避免依赖机器速度判断忙时冲突。未推送本轮变更。下一阶段仍为 I02。

<a id="i02-results"></a>
## 2026-12-19 · I02 单名额持久队列

**范围**　I01 修复先以 17c70f9 推送。I02 增量迁移到 V3，加入标题、入队时间、起止时间和索引。任务中心每 5 秒刷新分页结果。领取事务先锁唯一名额再锁队首，提交后才开始执行。排队代次为 0，首次运行代次为 1。沿用 I01 依赖基线。

**命令**　在根目录执行以下 PowerShell 命令。迁移验收单独使用两个本地验收库，i02_empty 由空库升级，i02_copy 在升级前从空闲的 V2 devflow_test 复制，含至少一个已结算的远端任务。两库属 flow_migrate，分别设置 FLYWAY_URL 并按 scripts/setup.ps1 的迁移步骤运行 flyway:migrate。不要指向正在执行任务的库。

```powershell
$env:MAVEN_ARGS='-DpublicGit=true'
powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify.ps1
Remove-Item Env:MAVEN_ARGS
. ./scripts/env.ps1
./mvnw.cmd -B -ntp -f server/pom.xml verify '-DmigrationCheck=true' '-Dit.test=MigrationIT' '-Dtest=AgentTest#legacyTitle'
```

**AC02 与回滚**　缺失验收条件、越权仓库、未知 Agent、空白和超长标题均未入队。同号并发得到 200、201 和同一任务 #97，模型会话与 RUNNING 事件各一次。修改标题或说明均为 409。占位并写入运行事件后注入异常，事务回滚，名额为空，任务只保留 QUEUED 事件，恢复轮询后正常领取。

**AC03**　两个 HTTP 客户端交替提交并用测试信号控制结束。#97 执行时容量 1/1，#98、#99 排位 1、2。数据库记录的两次交接间隔为 1021 和 1012 毫秒，前两项保留待验收，执行区间无重叠。另一次 #86～#88 分别为 1025 和 1019 毫秒。

**迁移与重启**　空库启动返回 0 条。V2 副本共 72 条，迁移前、迁移后和两次启动后，按主键排序比较原任务列（含验收结论）、事件及补丁全行。三组摘要始终为 1b1b16858d8d0ae6ec7f95893203c49e、d05f05163cbd70f4dbb8478df5c9a47d、e4fa0c17c316f0afff599ca2c7d2e03d。两次不带标题重放远端任务 #79 都返回 200 和原记录，未创建 Git 缓存。业务库执行 setup 和 restart 后原数据摘要一致，浏览器核对新建表单、任务中心、#1 已通过状态、事件和补丁入口。

**回归与后续**　类型检查、3 项 Vitest、Vite 构建、9 项 Java 单测、FlowIT、PublicGitIT、独立 MigrationIT 和 163 项依赖校验通过。#106 真实只读抓取公开仓库并进入待验收。模型均为替身，未新增付费调用。I02 计划内无未完成项。下一轮按 [I03](plans/I03-isolation.md) 验证容器隔离、固定提交和资源限制。

## 2026-12-19 · I02 审查回归

**事务时序**　用 javap 核对项目编译结果和 spring-tx 7.1.1。原有方法引用选中 transactional(Mono)，该重载使用 singleOrEmpty 等待完成。创建和领取现在显式传入 Mono。FlowIT 在 beforeCommit 暂停，另一条连接仍读不到新任务或新占位，下游未收到创建结果，执行器尚未启动。放行后执行器读到同一代次的 RUNNING 并成功写入 EDIT。创建提交回调抛错时没有返回成功结果，数据库无残留任务。

**其他整改**　本机任务的排位、排队数、总数和分页统一身份范围，调度仍按全局 FIFO。补充非法页码提示。前端提交函数和按钮共用标题校验。

**验证**　执行 `powershell -NoProfile -ExecutionPolicy Bypass -File scripts/verify.ps1`。前端类型检查、3 项 Vitest、构建、9 项 Java 单测、3 项 FlowIT、1 项 MigrationIT 和 163 项依赖核对通过。FIFO 交接为 1024、1021 毫秒。自动迁移回归覆盖空库安装、V2 合成历史数据升级、两次启动重放与原记录比对，运行后确认临时库清理完成。可选外网 PublicGitIT 本轮未启用。

<a id="i03-results"></a>

## 2026-12-19 · I03 逐任务容器隔离

**交付**　领取事务提交后，控制面从固定提交提取唯一授权文件。容器仅装入文件工具、校验类、Jackson 和离线 Git。双方按 UTF-8 JSON Lines v1 校验任务号、代次与消息类型，每行上限 512 KiB。控制面持有 Spring AI 会话、Git 认证和数据库连接。正常退出并确认容器回收后发布补丁。超时或重启按实例、任务和代次清理，Docker 未确认时每两秒重试，名额继续占用。没有新增数据库迁移。

**复验**　项目根目录运行 `.\scripts\verify.ps1`。包含前端类型检查、3 项 Vitest、Vite 构建、执行镜像构建、9 项 Java 单测、FlowIT、IsolationIT、MigrationIT 和 163 项依赖核对。两个外网测试默认关闭。本轮另在独立 PowerShell 进程设置 `$env:JAVA_TOOL_OPTIONS='-DcloudIsolation=true -DpublicGit=true'` 后运行同一脚本。CloudIsolationIT 需要该仓库完整历史和 GitHub 分支写权限，仅在随机 `codex/i03-<UUID>` 引用上用租约创建、推进、删除两个既有公开提交对应的临时分支。PublicGitIT 只读公开仓库。模型均使用替身。

**AC04**　#138 占住名额时，本地 #139 和 GitHub #140 从 A（`47d085f`）入队。两个来源推进至 B（`4625534`），云端缓存也已更新。注入无效 HTTPS 认证后新请求得到 `FETCH_FAILED`，按请求号查无任务。释放名额后两个补丁都命中 A 独有的命令，在同名 `scripts/verify.ps1` 分别加入 greeting-demo、cloud 标记，互不串用。再次读取两个来源仍为 B。IsolationIT 对照本机和容器的读、替换、结束及统一补丁，验证新 HOME 看不到前一任务标记，强制终止后可跨会话回收。协议拒绝串任务、旧代次、截断和超长帧，数据库拒绝旧代次事件及结果。

**环境**　单台 Windows 开发机，Docker Desktop Linux/amd64 引擎 29.10.2、Compose 5.8.1。固定基础镜像见[依赖表](DEPENDENCIES.md)。实测 Microsoft OpenJDK 21.0.13.1+2、javac 21.0.13.1。基础镜像缺 Git，校验源码后编译 Git 2.56.1，关闭可选 Rust 和网络传输依赖。本次本地镜像 `devflow-worker:i03` 摘要为 `sha256:7bec4a52d93b04f3200d3088d14f7da760ff8f0077e4d549063cfdd127f4abff`，重建时构建证明等信息可能导致摘要变化。

**隔离与资源**　实测 UID 101、只读根目录、独立 32 MiB tmpfs、仅 lo 网卡、数据库端口不可达。无宿主挂载、Docker 套接字或模型和 Git 凭据。CPU 配额 100000/100000，内存及内存加交换各 512 MiB，PID 上限 128，Java 堆上限 192 MiB。#144 → #145 → #146 两次交接为 1020、1025 ms，上一个容器均已移除，最多占用 1 个名额。#144～#153 含失败路径的 10 个替身任务从领取到结束 P95 为 1.88 秒，不含排队和真实模型延迟。

开发机 Docker 可见 12 CPU、约 7.6 GiB。按运行中容器采样 cgroup 的 memory.peak、pids.peak，观察到最高 49,098,752 字节和 23 个进程或线程，隔离用例 oom、oom_kill 均为 0。采样含探针，不覆盖每个容器退出前的最后瞬间。同期主机可用内存采样最低约 1.56 GiB，测试 JVM 工作集约 257 MiB，PostgreSQL 快照 104.2 MiB，D 盘余量约 866 GiB。未做 2 核 4 GB 整机压测。

**AC11 脱敏**　#150 的替身向替换文本和模型标识注入虚构凭据。浏览器打开测试库 `/#/150`，第 2 轮和最终状态均显示“补丁未通过范围或内容检查”，未显示凭据或下载入口。下载接口返回 404，数据库没有该任务的补丁，扫描事件表、补丁表、测试与应用日志均未命中虚构密钥。验收后 `docker ps -a --filter label=devflow.instance` 无结果，名额为空，本轮临时数据库与 GitHub 临时分支均已清理。

**结论**　本轮 8 项集成测试全部执行并通过，I03 计划内无未完成项。调试时修正了 Git 编译选项和 Windows 调用容器 Shell 的引号问题。会话用量未知。下一轮按 [I04](plans/I04-multi-file.md) 扩展多文件工具和补丁范围。AC11 的大日志截断仍属 I05 范围。

## 2026-12-19 · I03 审查整改

**启动与部署**　实例名和执行镜像在调度器创建前检查。默认标签统一放在 `application.properties`，构建脚本和运行时都接受 `DEVFLOW_WORKER_IMAGE`，任务按本次启动解析出的镜像 ID 创建。用打包后的 JAR 分别传入大写实例名和不存在的本地标签，两次都在启动阶段以退出码 1 结束，分别提示 `INVALID_INSTANCE` 和 `WORKER_IMAGE_UNAVAILABLE`。检查 JAR 目录，确认本机 Workspace 只留在测试源码。

**回收和结算**　超时后并行执行容器清理与停止记录，两个操作均确认后才能结算。停止或结算回执丢失时先核对名额、代次和状态。连接中断等暂时性故障按两秒间隔重试，第一次和之后每 30 次重试记录脱敏告警。永久状态冲突中止写入并记录错误，未确认的名额保持占用。FlowIT 模拟首次 Docker 清理失败，测试库任务 #176 在重试期间保持占位，第二次确认清理后才释放。未实际关闭共用的 Docker 引擎。

**进程与日志**　Docker 短命令在虚拟线程并发读取标准输出，128 KiB 输出完整返回，超过 1 MiB 继续排空并拒绝结果。任务协议的单行上限保持 512 KiB。补充替身异常正文、虚构凭据的日志断言。首次阻塞读取测试发现管道关闭后有迟到的异常堆栈，改由 Agent 在工作线程内转为工具结果。

**复验**　独立 PowerShell 进程设置 `$env:JAVA_TOOL_OPTIONS='-DpublicGit=true'` 后运行 `.\scripts\verify.ps1`，类型检查、3 项 Vitest、前端构建、镜像构建、15 项单测、10 项集成测试和 163 项依赖核对通过，含空库与历史数据迁移、真实 GitHub 只读抓取。未开启会推送临时分支的 CloudIsolationIT。

**阻塞与泄漏检查**　加载 `scripts/env.ps1` 后运行 `.\mvnw.cmd -B -ntp -f server/pom.xml verify "-DfullDeadline=true" "-DpublicGit=true"`。IsolationIT 用 Docker pause 暂停独立容器，让正式 Agent 的文件读取阻塞，同时挂起停止事务回执。完整等待 120 秒后验证管道退出、容器消失、写库恢复前未结算，恢复后仅按 TIMEOUT 结算一次。本轮 #206 真实只读抓取成功。复测结束后 Docker 无任务容器，测试库无占用名额或排队任务。日常回归用同一代码路径，预设任务已执行 112 秒。

FlowIT 运行期间曾出现一次 Netty ByteBuf 泄漏告警，创建栈未定位到具体请求。将只检查 HTTP 状态的用例改为同时消费并核对响应体。使用 `.\mvnw.cmd -B -ntp -f server/pom.xml test "-Dtest=FlowIT" "-Dio.netty.leakDetection.level=paranoid"` 复跑 4 项测试均通过，未复现告警。该次复测不能单独证明原告警的根因。未进行 2 核 4 GB 整机压测。

<a id="i04-results"></a>

## 2026-12-19 · I04 多文件工具与补丁

**交付**　默认单文件，目录模式需显式选择且服务端授权。内置演示库允许目录，自定义本地仓库需设置 `DEVFLOW_LOCAL_DIRECTORY=true`，云端保留单文件。创建和领取时检查授权，控制面与容器各限制 12 轮，领取至检查共 300 秒。基准限制为 128 个普通 UTF-8 文件、合计 2 MiB、每个 32 KiB。容器逐文件接收，补丁分帧传回。V4 保留历史任务范围，新增文件统计，网页按路径折叠和下载。

**AC13 改码**　本机 `greeting-demo/main` 固定在 `833863724c13f70be781df658b2431a74435b307`。业务库 #4 由 builtin 在禁网容器中改码。控制面请求智谱 glm-5.3-flash，强制思考，6 轮均报告该模型，依次为 `list_files → search → read_file → replace_text → create_file → finish`，合计 8,626 tokens，领取到结算 26.19 秒。页面显示 Greeting.java +5、GreetingTest.java +23，实测可单独折叠，事件、页面与补丁未见思考正文。

从 `GET /api/v1/tasks/4/diff?download=true` 下载 1,997 字节，SHA-256 与库内一致，为 `c6ffbf8d06b52bd7585b1f1665d5fab9b2b01b92272d3bd70611a70a45acf32a`。在开发机另行验证，先检查补丁内容。以下路径为本机留存，重跑时使用新目录。

```powershell
git clone --no-local -c core.autocrlf=false .local/greeting-demo .local/i04-verify4
Push-Location .local/i04-verify4
git switch --detach 833863724c13f70be781df658b2431a74435b307
git apply --check ../i04-4.patch
git apply ../i04-4.patch
javac -encoding UTF-8 Greeting.java Check.java GreetingTest.java
java -ea GreetingTest
java -ea Check
Pop-Location
```

输出 `All tests passed!`、`4 checks passed`，覆盖 null、空串、纯空格和 Alice。示例补丁注释误写了 javac -ea，实际只给 java 加 -ea，已在网页验收意见注明并确认 #4 进入 ACCEPTED。未改动源仓库，平台未执行仓库命令。此前 #2 第五轮 create_file 参数或范围被拒，未保存原始参数。#3 发现 check-ignore 不兼容 --literal-pathspecs，改为仅此命令使用已校验的 NUL 分隔路径输入，两个失败任务均无产物。

**AC15 与兼容性**　DirectoryTest 用替身模拟非唯一匹配，重读确认原文不变后修正并新建测试。FlowIT 验证越界 TOOL_DENIED、连续 12 次读取 STEP_LIMIT、缺文件和双范围各 400、云端目录 403。旧单文件工具拒绝额外路径和新建。AgentTest 用本机 HTTP 流验证分片聚合、强制思考、关联 ID 和思考上下文，截断、纯文本、多调用和非法 JSON 不产生动作，401 映射 AGENT_FAILED 且工具调用为零。

**AC10**　FlowIT 在独立临时 Git 副本提交 A、暂存删除 B、修改 C、新增未跟踪的 `测试 Test.java`，同时写入基准忽略的 build/log。测试库 #227，基准 `4af06e91315e879c67871614b75ebed1394a99b4`。真实 HTTP 预览和下载均包含四处变化，忽略项未出现。在另一干净副本执行 git apply --check 和实际应用，逐项核对内容和删除结果。额外启动测试库服务的命令被自动审批拦截，改用测试库保存的 #227 补丁与统计只读回放 Vue 构建产物，浏览器显示四项增删数依次为 +1/−1、+0/−1、+1/−1、+1/−0。另有 #239 从目录请求经替身模型与真实容器生成两个文件的补丁并通过幂等重放。

**回归与资源**　执行 `.\scripts\setup.ps1` 从 V3 升至 V4。独立 PowerShell 进程设置 `$env:JAVA_TOOL_OPTIONS='-DpublicGit=true'` 后运行 `.\scripts\verify.ps1`，退出 0。类型检查、3 项 Vitest、前端构建、镜像、19 项单测、13 项集成测试和 163 项依赖核对通过。含空库安装、V2 历史迁移、#243 真实 GitHub 只读抓取、容器链接拦截、12 轮和超过 512 KiB 的分帧回传。未启用另行推送临时分支的 CloudIsolationIT。运行 `.\scripts\restart.ps1` 后确认旧任务 #1 的统计可读、#4 仍已通过。

单台 Windows 开发机，Docker 可见 12 CPU、约 7.6 GiB，D 盘可用约 866 GiB。隔离探针采样 memory.peak 46,768,128 字节、pids.peak 19，oom_kill 为 0。#230～#240 含失败的 11 个替身任务从领取到结束 P95 为 2.04 秒，最多占 1 个名额。结束时测试库无等待或执行任务，Docker 无任务容器。未做 2 核 4 GB 压测，超时回归预置已执行 292 秒。开发会话用量未知，未发生上下文压缩。

**后续**　I04 五项验收均已完成。下轮按 [I05](plans/I05-sse.md) 处理 AC05、AC11 的 SSE 补发、慢连接和日志截断。关联重做仍留给 I08。

<a id="i05-results"></a>

## 2026-12-19 · I05 事件可靠性与断线恢复

**环境与命令**　单台 Windows 开发机，Docker 可见 12 CPU、约 7.6 GiB 内存，D 盘可用约 866 GiB。分别对 devflow 和 devflow_test 执行 Flyway migrate 到 V5。使用 `npm.cmd install --prefix .local/i05 playwright-core@1.66.1 --no-save`，在独立 PowerShell 中执行 `$env:I05_BROWSER="1"; .\scripts\verify.ps1`。采用真实 PostgreSQL、WebFlux、Chrome 和 Vue 构建产物，编号日志使用测试替身，无模型费用。

**AC05**　测试库 #263 每秒写一条，30 条日志序号 3～32，写入间隔 P95 为 1010.5 ms。排队和运行先占两个序号。Chrome 在第 8 条日志后由回环代理断开网络 10 秒，首次、重连、刷新游标依次为 0、10、0。两次页面比对均为 1～30 各一次且有序，任务代次与运行事件数均为 1。在独立请求中通过验收，原页面自动更新且未重开事件流。

**AC11**　#264 写入 HTML、虚构凭据和大日志，剩余 2 字节放不下下一完整汉字，6 次并发追加只写一条截断提示。保留 2,097,150 字节，仍有 CHECK、FAILED 和 end。Chrome 验证标签保持文本，事件库和应用日志无测试密钥。#244～#246 分别在结算边界注入 1,048,577 字节、含空字符、含已配置测试密钥的补丁，均为 DIFF_BLOCKED，详情操作为空、下载 404、产物表无记录。

**慢订阅与事务**　FlowIT.logBudget 在回滚日志事务后同时运行仅请求一条的慢订阅与正常 HTTP 订阅。慢订阅只查询首批 64 条，正常端连续收到 134 个持久化事件和 end，无回滚内容。取消慢端后从末序号订阅仍只收到 end。

**调试记录**　首轮 I05 测试通过，但 IsolationIT 的容器查询超过 100 ms 时轮询信号溢出。改为查询繁忙时跳过采样，保留原回收时限。Chrome 子进程输出由测试代码读取，避免直接写入 Maven 测试通信通道。开发会话用量未知，未发生上下文压缩。

**最终回归**　`.local/i05final.log` 记录 BUILD SUCCESS 与 I01 OK 163 dependencies。前端类型检查、构建、4 项 Vitest、19 项后端单测、16 项集成测试通过，含空库和 V2 历史升级。未启用可选的 PublicGitIT、CloudIsolationIT。Chrome 再次通过 #286 断网重连和 #288 日志验收。#286 同时另开 HTTP 订阅，每收 3 条断开，11 次订阅拼接为连续序号 1～33。5 个空闲订阅共用最多 4 个连接，15.42 秒完成无序号注释心跳测试。回归后 Docker 引擎不可用，未再次查询测试库，以上实库统计取自首轮。未另采集峰值占位和端到端耗时 P95。

**后续**　I05 四项验收均通过。下轮按 [I06](plans/I06-lifecycle.md) 处理 AC06～AC09 的取消、超时和重启恢复，再进行 2 核 4 GB 轻量负载验收和演示。

## I06 · 2026-12-19

执行 scripts/setup.ps1、mvnw.cmd -B -ntp -f server/pom.xml clean verify -Dit.test=FlowIT、web 的 typecheck 和 test。19 单测、10 实库集成和 4 前端测试通过。替身模型等待时 #336 取消、#337 五秒超时，订阅各取消一次。重复取消队首保持零代次，延迟清理期间占位，迟到补丁未发布。恢复调用验证 INTERRUPTED。FIFO #326～328 交接 1014、1025 ms。详见本机 .local/i06b.log。历史 M01～M04 记录保留。真实模型、升级、完整构建和负载随 I09 复核，尚未验证指定 Linux 拓扑和强杀 Java 后的所有恢复场景。

## I07 · 2026-12-19

执行 setup、web typecheck/test/build、Maven clean verify -Dit.test=FlowIT、scripts/verify-migration.ps1。19 单测、11 项 FlowIT、4 项前端测试和独立 MigrationIT 通过。三会话验证匿名 401、跨成员详情/流/下载/写入拒绝、CSRF、队列标题隐藏、停用关流、旧会话失效和重新登录。升级夹具的同名 local 成员无法读取原记录，管理员旧链接和补丁可用，迁移前后比对通过。测试客户端登录后须保留刷新 CSRF 时轮换的 Cookie。历史请求号仍归原主体，管理员不会重放成自己的任务。记录见本机 .local/t7d.log、.local/m7.log。真实模型与多人负载留至候选版本。

## I08 · 2026-12-19

执行 setup、web typecheck/test/build、Maven clean verify -Dit.test=FlowIT。19 单测和 10 项集成通过，余下一项旧断言要求失败任务没有任何操作。更新为只能重做且仍禁止下载后，单独复跑 FlowIT#blockedDownloads 通过。实库覆盖异人重做 403、缺基准 409、分支前移、审核 200/409、查询来源与下载审计。完整回归见 I09。

真实智谱 glm-5.3-flash，演示成员 demo_i09，固定 833863724c13f70be781df658b2431a74435b307。#5 仅修复问候语，下载后驳回。#6 第二轮 AGENT_FAILED，无产物，诊断保留。明确要求只读 Greeting.java、每轮调用一个工具，从 #5 再次重做得到 #7。两个独立副本 git apply --check、应用、javac、java -ea Check 都输出 4 checks passed，#7 另编译并运行新增 GreetingTest 四条断言后通过。临时 Node 客户端提交验收后退出时触发 Windows libuv 断言，已独立查询数据库确认 ACCEPTED、审计与两个下载摘要一致，无重复提交。

## I09 · 2026-12-19

[验收矩阵与命令](I09-results.md) · [五分钟体验](DEMO.md)

已完成开发机回归。完整 verify 启用 I05_BROWSER 和 I09_LOAD，19 单测、19 集成、4 前端测试及 I07 依赖树通过。Chrome #446 重连游标 0、10、0，#450 检查日志。三会话 #427 的 108 次列表 P95 为 19 ms，180 条日志显示 P95 为 484 ms。另跑 verify-restart、真实 GitHub 只读 #475、进程非零退出、保存失败、跨账号排队和分片取消成功。业务库 #5、#6、#7 使用真实智谱，#6 失败，#5 和 #7 补丁分别验证通过。Chrome 实测管理页、任务中心、账号切换、来源跳转、复制表单和旧记录隔离。

未测目标 2 核 4 GB Linux 单机及局域网客户端。开发机数据只代表回环环境。真实远端分支前移沿用 I03 证据。本轮没有部署公网服务。后续优先在目标环境复测，再按需进入 P01。


## P01 · 2026-12-20

[部署说明](P01.md) · 本机受控验收，云服务器尚未部署。

- 仅对 devflow_test 执行 Flyway migrate、validate，V9 成功。另用临时库验证空库和 V2 升级。业务库尚未迁移，升级后需逐仓库授权。
- 启用 I05_BROWSER、I09_LOAD 运行 .\scripts\verify.ps1。前端 4 项、单测 19 项、集成 22 项通过，2 项外网测试未启用，I07 依赖树 172 项一致。开发机 #484 的 108 次列表 P95 为 16 ms，180 条日志 P95 为 478 ms。Chrome #504 重连游标 0、10、0，#509 回放日志。加强成员写入事务、脱敏及证书检查后启用 I05_BROWSER 再跑完整回归，21 项集成通过，跳过负载和两项外网测试。
- AC01、P01 使用 FlowIT.permissions 和 revokeRepository，验证运行中撤权、SSE 结束、旧链接及新建、重放、重做、验收、取消被拒，抓取后入队复查，乙仍能查看和取消自己的任务。HttpsIT 真实 Netty + PKCS#12 验证安全 Cookie、拒绝异源及明文复用会话、错误主机名和 Git 不受信任证书。另用临时库与 Chrome 双账号走通 HTTPS 授权与撤销。修复列表加载结束误清密码后，重新执行前端类型检查、测试、构建和打包，快速录入复测成功。
- AC04 使用本机裸仓库模拟远端、真实 Git 和 Docker。FlowIT.lifecycle 模拟凭据作废，热缓存下新建及重做不入队，本地正常，换钥后能重做原 SHA。拒绝白名单外地址。临时 SSH 服务配合 GitProcess 更换主机公钥，匹配时进入身份认证，错配时在认证前断开。IsolationIT 验证无挂载、无外网、无 Docker 套接字和控制面凭据。AC11 检查日志、补丁、审计和浏览器显示。
- 回归出现 Netty ByteBuf 告警，严格检测指向 HTTP 客户端。修正 FlowIT 多处仅检查状态未消费响应体的问题。执行 .\mvnw.cmd -B -ntp -f server/pom.xml test "-Dtest=FlowIT#revokeRepository+permissions+logBudget,HttpsIT" "-Dio.netty.leakDetection.level=paranoid"，4 项通过且未复现，继续观察。
- 未轮换真实云端凭据、推送外部仓库或调用真实模型。仅探测 SSH 主机公钥，等待独立控制台核验指纹，未发送登录密码。下一步在目标机检查环境，部署回环 HTTPS，复测实际客户端后再决定团队入口。


## P01 云端受控部署 · 2026-12-20

[操作与安全组](P01.md) · 续接上条记录，完成目标机部署和独立客户端验收。用户选择首次连接信任，SSH 使用首轮观测的主机公钥固定后续连接，未通过独立控制台复核。凭据不写入仓库。

- Ubuntu 22.04，2 核、3719 MiB，Docker 29.1.3，Microsoft OpenJDK 21.0.13.1。上传后校验 JAR 和镜像归档的 SHA-256，工作镜像 6c8348ccb90e，PostgreSQL 17.12 镜像 d37cf83f4258。Flyway 通过 SSH 隧道对 devflow_test、devflow 分别执行 migrate 和 validate，两个库均到 V9。迁移隧道已关闭。
- 独立测试进程在云端使用模型替身、真实 Git 和任务容器。测试库任务 #1 固定 833863724c13f70be781df658b2431a74435b307。运行中撤销甲的授权，4 秒内 SSE 结束，任务仍在运行。旧会话访问详情、事件、预览、下载、取消、验收、重放及重做均为 403，乙仍有授权。任务完成为 PENDING_REVIEW，管理员下载补丁验证成功，甲仍为 403。审计含两次授权、一次撤权、11 条拒绝和一次下载。docker inspect 实测无挂载、网络 none、只读根、101:101、512 MiB。隔离测试进程已停止，测试替身不进入正式 JAR。
- systemctl is-active devflow 和 is-enabled 均正常。ss -lnt 确认 8443 和 55437 均仅回环监听。客户端通过 SSH 隧道验证了自签证书、主机名、安全 Cookie、管理员登录和已配置的模型客户端。另用 Chrome 进入工作台、团队管理和退出，正式库仅管理员、零任务。启动脚本通过断线重连验证。仅需管理 IP 访问 TCP 22。
- 根据用户选择已在独立受限文件配置现有智谱密钥，未发起付费请求，未验证供应商余额或实际推理。未做整机重启、长期压测或公网团队发布。站点证书 2027-12-20 到期，届时需提前换证并更新本机固定证书。后续可按需进行 P02 观测、P03 备份恢复。

## P02 · 2026-12-20

[内部排障与演练方法](P02.md)。Actuator 只映射 health、metrics、prometheus，管理路径检查回环对端及管理员身份，成员实测均为 403。未部署独立 Prometheus、Alertmanager 或外部告警。

- 启用 I05_BROWSER、I09_LOAD 运行 .\scripts\verify.ps1。19 单测、23 集成、4 前端测试通过，跳过两项外网测试，P02 依赖树匹配 187 项。开发机任务 #573 列表 108 次 P95 18 ms，日志 180 条 P95 495 ms。
- FlowIT.diagnostics 在结算和首次名额复查注入连接失败，#574 代次 1 的 SETTLE 重试后 2019 ms 结算 ARTIFACT_FAILED，无补丁或重复终态，期间列表可用。恢复采样为池已借出 0、等待 0、订阅 0、队列 0、占位 0、JVM 线程 42。FlowIT.failureSettlement 终止实际任务容器，#602 代次 1 的 EXECUTE 在 604 ms 内结算 AGENT_FAILED 并释放名额。
- 同一台 2 核 4 GB Ubuntu 服务器上另启隔离 P02 测试实例，复用 devflow_test。外部 Chrome 通过个人隧道与 HTTPS 访问，三个会话每五秒请求列表，单容器每秒一条日志。无真实模型请求。第一轮 #2 列表 P95 156 ms、日志 P95 564 ms，运行时订阅 1、占位 1、池等待 0。该内核没有 memory.peak，首轮末尾采样报错，finally 正常回收。改用 VmHWM 并完整复测。
- 复测 #3 校时最短往返 54 ms。108 次列表 P95 158 ms、180 条日志 P95 538 ms，满足 1 秒和 2 秒阈值。控制面观测常驻峰值 339136 KiB，工作进程 59176 KiB。磁盘剩余 41 GB，最大占位 1，结束按设计标记 INTERRUPTED，残留容器与名额均为 0。临时实例和转发已关闭，正式服务仍为 P01。

## P03 · 2026-12-20

[备份和回退步骤](P03.md)。本机 Docker PostgreSQL 17.12 临时库，未写生产数据。使用 scripts/verify-recovery.py 验证离线窗口、受保护 Git 提交、密文认证、版本回退和原 SHA 重做。V10 只增加仓库版本索引。

- 2026-12-20 01:11:41 UTC 的加密样例包为 26043 字节，备份 4.02 秒，恢复 2.34 秒，保存在开发机 .local/p03-archives/verified.enc。密钥独立保存，未提交 Git。验证八张表全量摘要、引用 1/1、Git fsck 和补丁应用检查。缺引用时拒绝生成归档，密文被改动时拒绝创建恢复库。
- 还原 V9 样例后迁移至 V10，故意指定缺失的工作镜像，启动失败后切回 P02 JAR、内置 Vue 和配套镜像。验证已通过、已驳回、待验收三份结果，请求重放没有新增任务，API、事件及执行协议均为 v1。排队任务领取一次，实际进入独立容器，无模型凭据时按预期以 AGENT_FAILED 结算。旧应用提交验收后重新升级，结论保留，分支前移至 B 后仍按原始 A 重做。
- 第一次演练使用原 P02 镜像 ID。重建同名标签后 Docker 已不能解析旧 ID。逐字节核对 P02 和 P03 的 8 个执行类及 3 个 Jackson 依赖相同，另建固定发布标签。scripts/save-release.ps1 导出 JAR、镜像和 SHA-256 清单，后续发布应先归档。
- 按发布清单再次验证回退、重新升级和重做，全部通过。运行 scripts/verify.ps1，前端 4 项、19 单测、22 集成通过，3 项选测未启用，依赖树匹配 187 项。

## P04 · 2026-12-20

[资源预算与保留配置](P04.md)。本机 PostgreSQL 17.12 隔离库迁移至 V11，未在云端开启清理。模型用量按响应累计，最后一轮可能越过阈值。

- 设置 I05_BROWSER=1 后运行 scripts/verify.ps1。前端 4 项、单测 21 项、集成 23 项通过，3 项选测跳过，依赖树匹配 187 项。BudgetTest 验证次数和用量到限后没有额外请求，未知用量不计为零，超时、并发占用时阻止调用。
- RetentionIT 验证第 7 天前后重复扫描、待验收保护、验收意见留存、下载 410 与 403、30 天审计清理。模拟备份窗口、提交在途、共享 SHA 和 Git 锁冲突。解除冲突后再次扫描，引用成功释放，每个任务仅一条 EXPIRE 审计，原版本不可用时阻止重做。
- 与打包并行时演练应用启动失败。打包结束后运行 python scripts/verify-recovery.py --previous .local/releases/4a5d36f/app.jar --image devflow-worker:release-4a5d36f，样例恢复 2.11 秒。回退到 P03、事件与 API v1、队列、验收、重新升级和原 SHA 重做均通过。
- 未执行生产升级或真实付费请求。后续建议先核对生产保留期、备份和恢复结果，再决定是否启用清理。

## R01 · 规划记录

已将[按业务模块拆分前后端](plans/R01-modules.md)加入后续计划，建议在 P04 后分批实施。本次仅整理计划，尚未移动代码或改变运行行为。

## R01 · 业务模块拆分

沿用 API、表结构、路由和 Worker 帧协议，调用关系见 TECHNICAL。按阶段合并提交。I05_BROWSER=1 执行 scripts/verify.ps1，单元 21 通过，集成 23 通过、3 跳过。Chrome 验证 #711 续传游标 0、10、0 和 #717 日志，迁移回放、撤权、取消释放、重复验收及容器隔离通过。整理领域依赖后再次 package -DskipTests，发布包以 spring.context.exit=onRefresh 加载并核对镜像。未做云端、三分钟负载和真实远端回归。回退用 e181bfe 重新构建应用和对应 Worker，无数据库变更。

## P05 · 受控离线验证

重建 Worker 后设置 DEVFLOW_VERIFY_GREETING=true 启动。默认关闭，只有内置 greeting-demo 的单文件 Greeting.java 命中，目录、自定义仓库和历史任务显示未运行。只读镜像内的 Check.java 以 javac -proc:none、java -ea 运行。控制面先回收前一个容器再重建工作树，测试只得到原文件和补丁。失败时将固定错误码返给同一会话，最多续编一次，共享原时限、步数和令牌预算。验证记录按代次和最终摘要读取，仍由人验收。

scripts/build-worker.ps1 和 Maven verify -Dit.test=FlowIT#verification -Dtest=BudgetTest 使用真实 Docker、PostgreSQL 和模型替身。#728 未运行，#729 第二轮通过，#730 两次失败，都可驳回。基准 833863724c13f70be781df658b2431a74435b307，镜像 sha256:fd59c6c6825fbab9092b114dfed370c7091e895dbe7723b8e4eb0db2a8076485。最终补丁分别为 29feb7c163a167c36f054f33f25398f46d907d75b84ce99c2ff00b619ee31936 和 3fc2347455dd07eeae83b7d84380f34119976f88d41c3e8a3875bf9d7556e0a6。前端 typecheck 和 4 个测试通过。未专门注入测试容器 OOM 或实测五分钟截止，后续补充故障注入。回退关闭开关或配套恢复 b6c8869。

## P06 · 单文件 Codex CLI 对比

按 [构建与验收说明](verification-and-codex.md) 使用 Linux x64 Codex CLI 0.179.0。校验 SHA-512、构建和版本检查通过，本次镜像 sha256:3c4858d5cd3569d24492a2df200252cbe62b50189022def1411a212229f7f99d。控制面为 CLI 提供固定的 Responses 出口，只发送一次请求，移除默认搜索与外部工具。CLI 在无网络容器中输出完整文件，退出并回收后才恢复文件工具。任务表保存 agent、请求模型，事件保留 CLI 版本。管理员开关默认关闭且重启复位。

- 设置 P06_CLI=1 和 P06_REAL=1，Maven verify -Dit.test=FlowIT#codex -Dtest=BudgetTest 通过。#738 真实 Spring AI / glm-5.3-flash 完成后驳回，#739 用相同 SHA 833863724c13f70be781df658b2431a74435b307 重做，下载两份补丁并通过 git apply --check。两次验收结论保留。#740 模拟认证拒绝，#741 取消，#742 超时，均未回退为内置执行。禁用后外部新建被拒绝，#743 真实智谱再次进入待验收。两次内置任务均按 read_file、replace_text、finish 执行。
- Codex 使用真实二进制和固定 SSE 模型替身。缺少独立 OpenAI 项目凭据，未进行真实外部模型调用、费用或模型能力验收，不声明可用于生产。后续仅在获得独立授权后复测真实响应、认证失败、预算与补丁质量。
- Chrome 执行 node scripts/verify-agents.mjs，通过固定接口验证管理员切换、单文件约束、失败提示、同源重做与禁用。已接入 I05_BROWSER 选项。本次另用 Worker 首帧和示例补丁验证空环境、200 MB 数组超出子 JVM 堆限制、提前退出、睡眠 15 秒。空环境断言通过，后三项均为 CHECK_FAILED。尚未触发内核级 OOM。
- 回退先禁用并排空外部任务，再恢复 6a473ff 的应用与 Worker。没有数据库迁移。
- 最终 I05_BROWSER=1、P06_CLI=1 运行 scripts/verify.ps1 成功。前端 5 项、后端单元 23 项、集成 25 项通过，云端隔离、公网 Git 和三分钟负载共 3 项跳过。Chrome #778 续传、#784 日志和 187 项依赖基线通过。新增的浏览器开关脚本另行执行通过，未发现取消时的迟到异常日志。

## X01 · 双实例会话

同机两套 Netty、隔离 PostgreSQL 与 Redis 8.6.10，执行 Maven verify -Dtest=BudgetTest "-Dit.test=SharedSessionIT,FlowIT#permissions+revokeRepository"。同一 Cookie 在对端读取本人身份，内存会话 0/1，Redis 共享 1/1。异地退出后已有 SSE 在 3 秒内结束，清空后需重新登录，断线拒绝访问，故障前后任务、补丁、审计与验收字段快照一致。故障注入后立即关闭测试上下文可见 Lettuce 重连线程退出告警。另测账号停用、仓库撤权。X01 树 200 项一致，确认 Lettuce 7.8.0.RELEASE 引入 redis-authx-core 0.1.1-beta2，未配置 AuthX 扩展。前端类型、5 项测试和构建通过。

本机用 docker compose --env-file .local/db.env --profile x01 up -d redis。各节点设置 DEVFLOW_SHAREDSESSION=true、SPRING_DATA_REDIS_PORT=56379、唯一 DEVFLOW_INSTANCE 和相同 DEVFLOW_SCHEDULERID（匹配唯一领取者，否则不领取）。共用数据库、受控 Git 缓存和站点，只有调度者恢复与清理。Redis 仅供受信应用访问，跨主机需单独配置 ACL 和 TLS。会话闲置 30 分钟到期。回退排空后保留一台，关闭共享并移除调度者设置，重新登录。未在生产多机启用。下一轮独立验证消息分发。

## X02 · AMQP 1.0 分发

V12 为旧队列补写 dispatch_outbox，新建在原事务内写入。指定调度者按空位通知队首，每秒补发已发未领的记录。适配器单线程、预取 1、确认在事务提交后。运行前迁移数据库，设置随机 DEVFLOW_RABBIT_PASSWORD，执行 scripts/start-rabbit.ps1 后启用 DEVFLOW_RABBIT_ENABLED=true。此脚本只用于本机隔离队列，跨主机须配 TLS、独立受限账号与预建持久队列 devflow.tasks。回退暂停提交、排空执行、停掉消息调度者，移除开关再启动，遗留消息经代次过滤。

- 本机 PostgreSQL、RabbitMQ 4.4.2、真实容器和替身模型，Maven verify -Dtest=BudgetTest "-Dit.test=FlowIT#lifecycle"。AMQP #799 → #801 → #802 间隔 231、227 ms。另跑 RabbitIT 验证入队后未发布、收到后未确认断线、错序、旧代次、重复与取消，唯一名额不被抢占。
- 关闭后 verify -Dtest=BudgetTest "-Dit.test=FlowIT#lifecycle+commitVisibility"，数据库 #819 → #821 → #822 间隔 1026、1026 ms，两组均满足 AC03。原方案没有超时，保留默认轮询。All 树 208 项通过。未模拟生产集群故障。下一轮测独立节点。

## X03 · 独立执行服务

执行 V13 后，控制面配置 DEVFLOW_NODES_ENABLED=true、DEVFLOW_NODES_URLS（逗号分隔的 https://主机:端口）、DEVFLOW_NODES_TOKEN（32～128 位随机字母数字或下划线、连字符）、DEVFLOW_NODES_TRUST 与 DEVFLOW_NODES_PASSWORD（只含受信证书的 PKCS12 文件及密码）。节点使用独立账号、相同版本 JAR 和固定 Worker 镜像，运行以下入口。每台仅配置 NODE_ID、NODE_BIND、NODE_PORT、NODE_STATE（独占持久目录）、NODE_TOKEN、NODE_TLS_STORE、NODE_TLS_PASSWORD 和可选 NODE_IMAGE。不要复制控制面环境。时钟须同步，端口仅允许控制面访问。

```sh
java -XX:ActiveProcessorCount=2 -Xmx256m -Dloader.main=io.devflow.remote.NodeServer -cp devflow-1.0.0.jar org.springframework.boot.loader.launch.PropertiesLauncher
```

仅内置文件工具走远端，P06 仍依赖控制面本机的专用 CLI 镜像。每 2 秒心跳，节点 10 秒超时，数据库租约 12 秒，不能续已过期租约。控制面重放工具动作比对补丁后才发布。原节点失联时禁止转派，恢复相同地址、状态目录和容器引擎后确认停止。切换前暂停提交并排空，确认 execution_slots 为空且没有未停止的租约，再关节点和开关，恢复原本机镜像。

本机两个独立 HTTPS 监听器共用测试 JVM 和 Docker，Maven verify -Dtest=RunnerTest "-Dit.test=RemoteIT,FlowIT#commitVisibility"。替身同 SHA 的本地、容器、远端补丁逐字相同。首测 20 次列表 P95 23 ms，#837～839 两次交接 1015、1012 ms。关闭 B 时 #840 仍持有名额，B 恢复确认停止后结算 INTERRUPTED，#841 继续，已验收 #837 不变。scripts/verify-restart.ps1 另测两次真实 Java 启动恢复，保留待审补丁与取消原因。尚未跨物理机跑三分钟负载，不推断扩容收益。下一轮验证只读复核。

## X04 · 单次只读复核

scripts/build-worker.ps1 重建本机与节点镜像后才能启用 DEVFLOW_SUBAGENT=true。默认关闭。首次 finish 前仅预览一次补丁（复核输入最多 128 KiB），独立智谱会话只有 report 工具，保留思考策略。只向父会话返回经校验的简短意见，事件标记 sub_review、结论、耗时和用量。失败或超限停止，不视作通过。回退关闭开关并重启。

Maven verify "-Dtest=BudgetTest,AgentTest" "-Dit.test=FlowIT#subReview" 与 test "-Dtest=SubAgentTest,BudgetTest" 通过。前端类型、5 项测试、构建通过。真实 PostgreSQL 和容器，模型替身复跑 P05 同 SHA 样本。单 Agent 的 verify-ok、verify-fail 均遗漏空白姓名，各 3 次 36 tokens，2872、2961 ms。复核后两项都报告遗漏，第一项修正，第二项仍遗漏，分别 7 次 84 tokens、6 次 72 tokens，2820、2853 ms。替身预设反馈，不据此推断真实模型收益或收费。另测拒绝写入、派生和伪造报告，取消与超时释放调用名额。下一轮验证人工选择的独立复核。

## X05 · 固定顺序的独立审查

V14 增加可选审查者与补丁内的独立意见。DEVFLOW_MULTIAGENT=true 后仍需用户逐项选择，与 X04 同开会拒绝启动。内置审查使用全新智谱会话。Codex 需先按 P06 核验镜像并由管理员开启，审查时只接收结构化输入，不能调用文件工具。执行者的容器回收确认后才启动审查，沿用原名额、父任务取消和总预算。按冻结的 SHA-256 一起保存补丁与报告。审查失败时明确记录原因和未知用量，保留可验收的完整补丁，整项任务取消或超时则不发布。关闭开关后历史报告仍随授权补丁可查，重做时需重新选择。

- 设置 P06_CLI=1，Maven verify "-Dtest=SubAgentTest,CodexTest" "-Dit.test=FlowIT#multiReview+externalReview" 通过。#854、#855 对调实现与审查角色，真实 CLI 0.179.0 + 固定 Responses 替身，CLI 用量各 30 tokens。内置模型也使用替身。#856、#857 与 X04 同一批 verify-ok、verify-fail 的单 Agent 结果对照，补丁均保持 3fc2347455dd07eeae83b7d84380f34119976f88d41c3e8a3875bf9d7556e0a6，遗漏均被报告，实际修改仍有两项未覆盖空白姓名。3 次 36 tokens 增至 4 次 48 tokens，端到端 2872、2961 ms 对比 3390、3002 ms。未调用真实付费模型，无法据替身推断实际质量或费用，保持默认关闭。
- #858～862 覆盖错误、审查超时、次数用尽、取消和回到单 Agent。Chrome 执行 node scripts/verify-agents.mjs 验证角色选择、范围变化、超时显示、重做和关闭。后续可在独立授权下用真实模型和更多历史任务复测。
- 跨阶段回归 I05_BROWSER=1、P06_CLI=1 运行 scripts/verify.ps1。V2 升至 V14 与空库迁移通过，31 项单元、30 项集成通过，云端隔离、公网 Git、原 I09 负载和 RabbitIT 按开关跳过。消息链路另见 X02。依赖 All 208 项一致。用正式 JAR 同开两个复核开关，启动按预期拒绝 REVIEW_MODE_CONFLICT。
- 跨阶段负载 scripts/verify-node-load.ps1 使用开发机上的两个独立 Java 进程（各限制 2 个可见 CPU，控制面堆 512 MiB、节点 256 MiB）、测试库与真实无网容器，Chrome 三个会话持续三分钟。108 次列表请求 P95 37 ms，180 条日志到页面 P95 488 ms，容器峰值 45,740,032 字节，D 盘余量约 926 GB。全程只占一个名额，200 秒延时模型替身完成后收到 FINDINGS，任务留待人工验收、无残留容器。未验证不同主机间的真实网络延迟。
- 最终补测 Maven verify "-Dit.test=RemoteIT,FlowIT#multiReview+failureSettlement" 通过 33 项单元和 3 项集成，覆盖互斥、超预算、落库回滚与节点恢复后再独立审查。另在 V14 复跑 RabbitIT 成功。前端类型检查、6 项测试、生产构建和 Chrome 用例均通过。

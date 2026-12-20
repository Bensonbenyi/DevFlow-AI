# DevFlow-AI 技术设计

> 技术基线 v2.1 · [PRD v2.3](PRD.md) · [面试演示](DEMO.md) · [版本与校验值](DEPENDENCIES.md) · [迭代计划](plans/README.md) · [先做 I01a](plans/I01a-foundation.md)

**优先交付能在一台 2 核 4 GB 服务器复现的实习面试作品。** 以模块化 Java 应用和 PostgreSQL 起步，Vue 产物随应用发布。I02～I06 在同一份任务、版本和事件记录上加入单名额排队、逐任务容器、断线恢复与取消，到此完成面试版。账号、审计、共享部署和多节点分别按需扩展。

## 1. 固定技术栈

| 能力 | 首次使用 | 实现 |
| --- | --- | --- |
| 开发、构建、执行 | I01a | [Microsoft Build of OpenJDK 21.0.13.1+2 LTS](https://learn.microsoft.com/java/openjdk/download#openjdk-21)，UTF-8，Maven 3.9.16、Wrapper 3.3.4。I03 起固定 Microsoft JDK 21 Linux 镜像摘要 |
| Web 与流式事件 | I01a / I01b | Spring Boot 4.2.1、[Spring WebFlux](https://docs.spring.io/spring-framework/reference/web/webflux/new-framework.html) 7.1.1、Reactor Core 3.9.1、Reactor Netty 1.4.1、WebClient、SSE。WebTestClient、StepVerifier、JUnit Jupiter 6.1.3 |
| 前端 | I01a | [Vue 3.5.48](https://vuejs.org/guide/typescript/overview.html)、TypeScript 6.0.3、[Vite 8.4.4](https://vite.dev/guide/)、Vue Router 5.7.5。Node.js 24.15.0、npm 11.12.1 仅用于构建、开发和测试 |
| 数据与演进 | I01a | [PostgreSQL 17.12](https://www.postgresql.org/support/versioning/)、[Spring Data R2DBC](https://docs.spring.io/spring-data/relational/reference/r2dbc.html) 4.2.1、r2dbc-postgresql 1.1.3.RELEASE、r2dbc-pool 1.0.2.RELEASE。独立执行 Flyway 12.11.0 迁移 |
| 代码源 | I01a～I01b | Git 2.56.1，Windows 2.56.1.windows.1。本地及云端只读仓库共用一个基准提交与补丁协议 |
| 自研 Agent | I01c | [Spring AI 2.1.1](https://docs.spring.io/spring-ai/reference/get-started/project-setup.html) 的 `spring-ai-openai` 接入智谱 [GLM-5.3-Flash](https://docs.bigmodel.cn/cn/guide/models/vlm/glm-5.3-flash)。思考始终开启。Java 自研工具循环、授权、预算、停止与结果判定 |
| 部署 | I01a / I03 | I01a 可用同版本本地 PostgreSQL 或 Compose 数据库。I03 使用 Docker Engine / CLI 29.10.2、Compose 5.8.1 及每任务独立容器 |
| 选做能力 | I07 及以后 | [Spring Security WebFlux](https://docs.spring.io/spring-security/reference/reactive/configuration/webflux.html) 7.2.1、Netty HTTPS、Actuator 4.2.1、Micrometer 1.18.1、Prometheus、Alertmanager、pg_dump / pg_restore、独立外部 CLI 镜像 |

完整 Maven 坐标、前端锁文件、镜像与可选扩展见[依赖清单](DEPENDENCIES.md)。面试版只用 I01 依赖组合，无需 Redis、消息队列、独立前端、常驻监控服务或外部 Agent。

### 1.1 工程和交付物

- `server/` 是 Maven 工程，根包 `io.devflow`。依赖方向为 Web / 调度入口 → 应用用例 → 领域规则。存储、仓库、模型和执行适配器实现应用层接口。领域层只处理命令、状态与授权规则，禁止直接依赖厂商 SDK、数据库表对象或 Docker。
- `web/` 以 Vue 单文件组件和 `<script setup lang="ts">` 开发。`api/` 管理带类型的请求和事件 DTO，`features/tasks/` 组织表单、状态、日志、Diff 和验收，`useTaskEvents` 处理连接与去重。按需增加身份、队列及后台页面。用哈希路由支持刷新和任务深链接。
- Vite 开发服务器代理同源 `/api/v1`。发布时先类型检查和测试，再把 `web/dist/` 作为 Maven 构建资源复制到 JAR 的 `static/`，不提交构建产物。I03 的执行器入口禁止启动 Web 服务和数据源。前端不包含模型密钥、Git 地址凭据或数据库连接串。
- `server/src/main/resources/db/migration/` 只追加版本化 SQL。每次发布记录前后端提交、锁文件、数据库版本、迁移版本及执行镜像摘要。上一版应用与新表结构的兼容性是发布回退的前提。

## 2. 模块、接口与执行边界

```text
Vue 工作台 ── REST / SSE ── WebFlux + Netty
                              │
                 TaskService / AccessPolicy ─── TaskStore + EventStore + ArtifactStore
                     │          │                      │
              RepositorySource  │                 PostgreSQL / R2DBC
              本地 / 云端       │                      │
                           调度器领取任务 ←────── 任务、名额和已提交的事件
                                │
                        ExecutionRunner
                  本机 → 容器 → 可选远程节点
                                │
                        AgentAdapter
                  builtin              外部 CLI
                 │       │
              Workspace  ModelClient → Spring AI → 智谱
```

| 边界 | MVP 的实现和返回值 | 以后可以怎样替换 |
| --- | --- | --- |
| `AccessPolicy` | 从服务端取得固定 `local` 身份，校验仓库、分支、操作和任务归属 | I07 接入响应式会话，P01 增加仓库授权。用例始终接收同一类操作者 |
| `RepositorySource.resolve` | 按 `repoId + branch` 得到 `Mono<Baseline>`。记录来源类型、完整 SHA 和受控快照引用 | 本地目录和云端地址共用契约。X03 只传授权快照，不向执行节点发送源凭据 |
| `TaskStore`、`EventStore`、`ArtifactStore` | 单次读写返回 `Mono`，分页和事件读取返回 `Flux`。三者共用 R2DBC 事务 | 增加查询索引、审计和归档。若将补丁移入对象存储，先写不可变对象，再提交引用，失败清理孤立对象 |
| `ExecutionRunner.run` | 本机临时目录运行，返回 `Mono<RunResult>`。携带 `taskId + attempt + deadline` | I03 换成容器，X03 再加租约与心跳。旧代次的事件和结果均被拒绝 |
| `AgentAdapter.run` | `Mono<AgentResult>`，默认选择 `builtin`，可由管理员启用已核验的单文件 `codex` | P06 添加外部适配器。各版本复用任务、事件、停止和补丁验收契约 |
| `ModelClient.next` | Spring AI 模型流完成后返回 `Mono<ModelAction>`，每轮只交付一个已解析的候选动作 | 更换厂商时只替换协议适配器，工具权限和执行判定继续由平台掌握 |

应用维护状态机和预算。执行器只能发出动作事件与候选结果。控制面检查代次、任务状态、退出结果、产物和清理结果后，决定是否转入待验收。表内接口从使用它的阶段才实现，扩展点用测试替身验证。

### 2.1 自研 Agent 与 Spring AI

1. `BuiltinAgentAdapter` 负责上下文、动作顺序、工具权限、时间和次数。`descriptor()` 返回稳定 ID、版本、名称和能力。`run(request, workspace, events, cancellation)` 复用 [PRD §3](PRD.md) 的契约，事件写入返回 `Mono<Void>`。失败、超时和取消各有明确原因。
2. 模型适配器用 [OpenAiChatModel](https://docs.spring.io/spring-ai/reference/integrations/models/openai/chat.html) 的 `stream(Prompt)` 调智谱[兼容接口](https://docs.bigmodel.cn/cn/guide/develop/openai/introduction)。基址 `https://open.bigmodel.cn/api/paas/v4`，请求到 `/chat/completions`。API Key 从服务端注入。禁用 SDK 自动重试，避免隐式突破预算。使用[手动工具循环](https://docs.spring.io/spring-ai/reference/tools/index.html)，不启用自动执行工具的 Advisor。
3. 请求固定 `model=glm-5.3-flash`、`tool_choice=auto` 和 `stream=true`。通过 `extraBody` 发送 `{"thinking":{"type":"enabled","clear_thinking":false},"tool_stream":true}`。开启 `replayReasoningContent`。`clear_thinking` 只控制历史保留。关闭思考的部署配置在启动时拒绝，任务试图覆盖则返回 `400`，页面只读。禁止静默换模型。
4. 同一轮只订阅一次。按[智谱流式工具协议](https://docs.bigmodel.cn/cn/guide/capabilities/stream-tool)合并分片，以完整结束标识和聚合后的调用为准，禁止逐片执行或重复拼接累计字段。缺失、多条、截断、非法 JSON 或纯文本结束均不执行工具，报 `AGENT_FAILED`。使用 `tool_call_id` 关联结果，按[思考模式协议](https://docs.bigmodel.cn/cn/guide/capabilities/thinking-mode)原样回传必要助手消息。`reasoning_content` 只在本次模型会话内存中保存，结束释放。页面、日志、事件、追踪、审计和补丁均不接收思考正文。
5. MVP 先 `read_file()`，再 `replace_text(old,new)`，最后 `finish(summary)`。旧文本必须非空且唯一。匹配失败不写入，返回错误供修正。未知工具、非法参数和越权报 `TOOL_DENIED`。I04 新增受限目录内查找、列举、新建和改写。模型不能指定命令或绝对路径。
6. I01～I03 最多 8 次模型调用、120 秒，I04 起最多 12 次、5 分钟。每轮请求超时取配置值与剩余总时限的较小者，超限分别为 `STEP_LIMIT`、`TIMEOUT`。仅记录模型标识、思考开启状态、调用时间、脱敏工具摘要和可得用量。认证失败报 `AGENT_FAILED`。

### 2.2 Git 来源与执行环境

| 来源 | 提交前如何确定基准 | 异常与权限 |
| --- | --- | --- |
| `LOCAL` | 从预置只读路径读取允许分支的已提交版本。使用 Git 对象和受控私有缓存，忽略工作树及暂存区 | 不在用户仓库执行切换、清理、写引用或推送。拒绝任意本机路径 |
| `REMOTE` | GitHub、GitLab、Gitee、企业 Git 均走标准 HTTPS / SSH。控制面在独立裸仓库中 [fetch](https://git-scm.com/docs/git-fetch) 指定分支，读取本次抓取的引用 | 管理员预置主机、仓库、分支白名单和凭据引用。校验 TLS / SSH 主机密钥，禁交互，限制协议、重定向和超时。凭据不拼进 URL、命令或日志 |

- 由服务端把 `repoId` 映射到固定来源，普通用户只提交允许的仓库 ID 和分支。先鉴权并检查已有请求号。按仓库隔离并发抓取，锁住解析与固化步骤。取不到目标版本时明确报错，不创建任务、不使用上次缓存冒充新版本。
- 两种来源都以完整提交 SHA 定位，在**平台私有缓存**中保留受保护引用，再保存数据库记录。异步清理无任务引用的临时对象。排队、执行和重做不重新解析分支。源仓库前移或强推不影响已保留基准。缺失时仅允许按原 SHA 恢复，失败则阻止重做或报 `PREPARE_FAILED`。缓存与业务记录分开备份。
- I01 仅提取一个已跟踪、普通、UTF-8 且不超过 32 KiB 的文件。校验 Git 条目类型、真实路径、敏感内容和根目录边界，拒绝符号链接、子模块越界与仓库脚本。只操作独立副本。Git 和 Docker 使用固定参数数组。
- I03 起每个任务一个 Linux 容器，非 root、1 CPU、512 MiB、128 个进程、独立 HOME 与目录。无特权模式、Docker 套接字、数据库、源凭据或跨任务挂载。标签包含实例、任务、执行代次。内置容器禁网。控制面经标准输入输出交换 UTF-8 JSON Lines，每条包含 `v=1`、任务号、代次、类型与有界载荷。父进程持有模型凭据和会话，核验预算并通过 Spring AI 调用，子进程只接收候选动作并执行获准工具。
- P06 逐个适配[非交互 Codex](https://developers.openai.com/codex/noninteractive/) 或 [Claude Code](https://code.claude.com/docs/en/headless)。外部 CLI 使用独立低额度凭据与限定网络出口，校验结构化完成标志和退出码。测试容器无网络、无模型密钥。

### 2.3 产物和响应式边界

- **生成补丁**。平台保有只读基准，进程结束后比对最终文件树，忽略工作副本的 Git 元数据和基准忽略规则排除的未跟踪文件。使用可信临时索引捕获已提交、已暂存、未暂存、新增与删除，拒绝符号链接、二进制、越界文件和已知密钥。空补丁报 `NO_CHANGES`，超过 1 MiB 或不支持的内容报 `DIFF_BLOCKED`。在干净基准上执行 [git apply --check](https://git-scm.com/docs/git-apply)，失败或不能保存报 `ARTIFACT_FAILED`。
- **发布结果**。确认补丁保存、环境清理成功后才进入待验收。失败或取消只展示已保存的脱敏诊断，无法确认清理时保留名额并重试。V5 在任务行记录日志字节数和截断标记。持有行锁时对凭据脱敏，按 UTF-8 完整码点切分，每条最多 16 KiB，累计保留前 2 MiB。超限提示只写一次，与日志和计数同事务提交，继续记录阶段与状态。控制面在结算前用本机已配置凭据复核补丁，密钥不传给工作容器。
- **非阻塞主链路**。控制器、用例、执行端口和数据库全程返回 `Mono/Flux`，普通 HTTP 出站用 WebClient。禁止在请求链中使用 `block()`、同步等待、裸 `subscribe()` 或跨线程共享可变模型会话。由 WebFlux 和受生命周期管理的调度器分别持有查询与执行订阅。浏览器断线只释放订阅资源。
- **阻塞边界**。命令启动、进程管道、文件访问、压缩及其他阻塞 SDK 在适配器内延迟调度到[独立有界线程池](https://projectreactor.io/docs/core/release/reference/faq.html)。限并发、队列长度和超时，持续排空进程输出，超载时明确拒绝或按队列规则等待。使用 `usingWhen` 等在完成、失败、取消路径清理资源。任务执行链收到停止信号时须停止子进程并确认退出，不能只依赖线程中断。

## 3. 数据、任务与接口

### 3.1 同一套持久化模型

I01a 就用 PostgreSQL。应用用 `spring.r2dbc.url`、运行账户和受限连接池。用 [DatabaseClient](https://docs.spring.io/spring-framework/reference/data-access/r2dbc.html) 写关键 SQL，`R2dbcTransactionManager` 和 [TransactionalOperator](https://docs.spring.io/spring-framework/reference/data-access/transaction/programmatic.html) 传递同一响应式事务。Flyway 在部署前用独立迁移账号及 JDBC 插件运行，业务进程不配置 JDBC 数据源。数据库不可用时拒绝新任务，不退回文件存储。

| 首次需要 | 记录 | 约束与后续演进 |
| --- | --- | --- |
| I01a | `tasks` | 递增 ID、创建人、请求号、规范化输入、仓库 ID / 来源 / 分支 / SHA、Agent 和模型标识、状态、阶段、代次、版本号、最后事件序号、时间、原因、验收人及结论。唯一 `(creator_id, request_id)`，状态与版本条件更新 |
| I01a | `task_events` | 主键 `(task_id, seq)`，事件版本、类型、时间、代次及脱敏内容。锁定对应任务分配递增序号。状态与事件同事务，提交后才对外可见 |
| I01a | `task_artifacts` | 每任务最多一份补丁，含内容、统计、摘要与生成时间。列表不载入正文，下载按任务鉴权。P04 可清理正文并保留过期标记 |
| I01a | `execution_slots` | 预置一行，记录占用任务及代次。I02 沿用该行，增加队列索引 `(status, queued_at, id)`。全局名额固定为 1，只有扩展实验才另行调整 |
| I07 / I08 | `users`、`audit_logs` | 稳定用户 ID 和唯一用户名。保留 `local` 为系统主体，历史仅管理员可查。新增来源任务号和只追加审计，按对象及时间索引 |
| P01 / X02 / X03 | `repository_grants`、可选出站事件表和执行租约 | 按用户与仓库唯一授权。使用消息分发时同事务记录待发通知。多节点下校验租约、代次与容量 |

### 3.2 一次创建、领取与收尾

```text
QUEUED → RUNNING → PENDING_REVIEW → ACCEPTED / REJECTED
   │        ├────→ FAILED
   │        └────→ STOPPING → CANCELED / FAILED
   └─────────────→ CANCELED
```

1. **提交**。同一创建人和请求号重放相同输入返回 `200` 与原任务，不再抓取分支。不同输入返回 `409`。并发冲突后重新读取并比对，不能只做插入前查询。检查权限和固定 SHA 后用短事务提交。I01 直接占唯一名额、创建 `RUNNING` 和首条事件，忙时返回 `409` 且无新任务。I02 改为写入 `QUEUED` 和入队时间。两者都由平台在提交成功后独立调度，关闭网页不停止任务。
2. **领取**。I02 单调度器每秒检查空位，先锁名额再按 `queued_at, id` 锁队首。用 [UPDATE … RETURNING](https://www.postgresql.org/docs/17/sql-update.html) 检查仍为 `QUEUED`，分配代次、占位、写事件一次提交。未更新行不得启动。严格 FIFO 不跳过锁定队首。网络、模型、Git、容器和 SSE 等待均在数据库事务外。
3. **停止**。取消、超时与完成竞争时，以任务状态、版本和执行代次为条件，只接受首笔合法更新。执行中停止先记原因，转 `STOPPING` 并终止模型流与进程，10 秒后仍未退出则强停。取消最终为 `CANCELED`，超时为 `FAILED / TIMEOUT`。迟到回调无权提交结果。
4. **结算**。`RUNNING`、`STOPPING` 占位。仅在清理完成后，原子提交补丁、结果、事件和名额释放。保存失败不发布，另行记录 `ARTIFACT_FAILED`。清理不可确认时保留名额并重试。重启先核对残留，运行中按 `INTERRUPTED` 结算，停止中保留原原因，排队任务继续，历史记录不自动重跑。
5. **人工决策**。只有创建人或管理员可验收，驳回意见必填，最多 1,000 字。条件更新 `PENDING_REVIEW`，并发仅一份成功，其余返回 `409`。通过只记录结论，不推送或合并。I08 允许失败、取消和驳回任务按原 SHA 新建关联任务，重新授权，使用新请求号及全新模型会话。

### 3.3 Web 与事件契约

统一前缀 `/api/v1`。DTO 用小驼峰，时间为 UTC ISO 8601，长整型任务号和 SHA 按字符串传输。错误含 `code`、可读 `message`、可选 `field` 与 `taskId`。参数错误 `400`、未登录 `401`、越权 `403`、不存在 `404`、状态冲突 `409`。同一版本只新增可选字段。破坏性变化单独开版本，旧客户端在迁移期复跑契约测试。

| 引入 | 接口 | 约定 |
| --- | --- | --- |
| I01a | `GET /options` | 仅给允许的仓库 ID、来源类型、分支和 Agent，展示只读模型与思考状态。无连接串及凭据 |
| I01b | `POST /tasks`、`GET /tasks/{id}` | 提交 `requestId, repoId, branch, file, description, acceptanceCriteria`。服务端固定身份、SHA 和默认 Agent。新建 `201`，详情含已提交状态、可执行操作及版本 |
| I01b | `GET /tasks/{id}/events` | `Flux<ServerSentEvent<TaskEvent>>`，序号即 SSE ID。I05 完成慢连接、连续补发与压力验收 |
| I01c | `GET /tasks/{id}/diff`、`POST /tasks/{id}/review` | `download=true` 下载统一补丁，验收提交 `ACCEPT` 或 `REJECT` 和意见 |
| I02 / I04 | `GET /tasks`、扩展创建 | 返回容量、排位和分页。I02 新客户端提交标题，旧请求由服务端派生默认标题。I04 仅显式指定 `scope=directory` 且已获授权时开放多文件。缺省为单文件，缺少文件或同时指定两种范围返回 `400` |
| I06 | `POST /tasks/{id}/cancel` | 重复取消已取消任务返回当前状态，迟到的回调不得覆盖结果 |
| I07 | `GET /csrf`、`POST /login`、`POST /logout`、`GET /me`、`GET/POST /admin/users`、`PATCH /admin/users/{id}` | 同源会话，写操作校验 CSRF。停用撤销会话和事件流。普通成员仅查全队摘要及本人完整数据 |
| I08 | `POST /tasks` 附 `sourceTaskId`、`GET /admin/audits` | 校验来源权限，按任务、操作者和时间追溯。切换 Agent 只发生在创建时 |
| P01 / P06 | `PUT/DELETE /admin/repositories/{repoId}/members/{userId}`、`PATCH /admin/agents/{id}` | 管理员增删仓库授权，启停已验证的适配器，旧链接同样鉴权 |

I01b 起，按任务以 `seq > cursor` 分批读取已提交事件，发送 `status/phase/log`，新订阅从 0 开始，断线按 `Last-Event-ID` 补发。采用有界批次、按需拉取、无数据时延迟重查，不为订阅长期持有数据库连接。15 秒空闲心跳。读完待验收或终态对应序号后发 `end` 并关流。Vue 按任务号和序号去重，组件卸载主动关闭。每个订阅一次读取最多 64 条，读取完成后才向客户端发送，慢订阅在消费当前页时不占用数据库连接。页面在待验收期间每 5 秒同步详情。I07 起停用或撤权立即停流。模型流与页面进度流独立。

I07 用 `SecurityWebFilterChain`、`ServerHttpSecurity`、`WebSession`、R2DBC 账户查询和 CSRF。写操作包括登录均需有效令牌，通过 `GET /csrf` 获取并在会话变化后刷新。身份来自响应式安全上下文。密码哈希在独立受限线程上执行。P01 使用 Reactor Netty HTTPS、PKCS#12 和安全 Cookie。运行时授权应复核当前权限，不能只依赖页面按钮。

## 4. 低配部署与扩展边界

**每台服务器最多 2 核 4 GB，台数不限。** 以下是小型示例仓库的部署建议和待测预算。首选单机，按同一负载记录是否通过 [PRD §9.3](PRD.md)。不以多台机器的资源总和替代单机实测。

| 部署选择 | 每台规格与建议磁盘 | 进程与职责 |
| --- | --- | --- |
| 默认 A，合计 1 台 | Linux x86_64，2 核 4 GB，40 GB SSD 含系统盘 | 一个 WebFlux 应用提供 Vue 页面、调度与 Spring AI。PostgreSQL 17、Git 缓存、Docker 与最多一个任务容器同机 |
| 可选 A + B，合计 2 台 | A 保持原规格。B 同为 Linux x86_64，2 核 4 GB，建议 30 GB SSD 含系统盘 | 若数据库与工作区持续争用内存或磁盘，把 PostgreSQL 迁到 B。A 沿用原应用与容器，全局仍为 1 个名额 |

**单机内存预算**

| 用途 | 起始预算 | 约束与观察方式 |
| --- | ---: | --- |
| Linux、Docker 守护进程与 Git | 1,024 MiB | 小型仓库，限制 Git 重操作并发，保留系统缓存余量 |
| WebFlux 与 Spring AI 主进程 | 1,024 MiB | 从 [JVM 参数](https://docs.oracle.com/en/java/javase/21/docs/specs/man/java.html) `-Xms128m -Xmx512m` 起步。堆外缓冲、线程栈和元空间也计入进程预算，检查峰值 RSS |
| PostgreSQL | 512 MiB | [shared_buffers](https://www.postgresql.org/docs/17/runtime-config-resource.html) 从 `128MB` 起步。[R2DBC 连接池](https://docs.spring.io/spring-boot/appendix/application-properties/index.html) `spring.r2dbc.pool.initial-size=1`、`spring.r2dbc.pool.max-size=4`。等待模型与 SSE 客户端时释放连接 |
| 单个任务容器 | 512 MiB | [Docker 运行限制](https://docs.docker.com/engine/containers/resource_constraints/) `--cpus=1 --memory=512m --memory-swap=512m --pids-limit=128 --network=none`。只启动文件工具入口，容器内 Java 堆上限先设 `-Xmx192m` |
| 合计 | 3,072 MiB | 其余用于波动，以主机实际可用内存为准。应用与数据库的预算均为进程用量估算，需实测 |

**如何控制峰值**

1. 在开发机先完成 Vue 构建、Maven 测试、JAR 打包和镜像准备。服务器只部署已构建产物，Flyway 迁移与应用启动错开。无开发机时分步构建，避免与运行任务重叠。无常驻 Node.js、模型推理进程或 GPU 要求。
2. 演示仅接入授权的小型仓库，例如 `greeting-demo`。Git 本地来源指服务器可读的预置路径。队列只保存基准引用，领取后才创建工作副本。文件与日志流分批处理，任务退出即清理临时目录。保护仍被任务引用的 Git 对象。预演前检查磁盘余量和旧镜像。
3. 记录主机可用内存最低值、应用 RSS、任务容器峰值、数据库用量、磁盘余量与是否发生 OOM。压力过大先缩小样例、移走构建、检查残留与连接泄漏。若数据库仍争用资源，暂停提交、排空任务，备份后迁至 B，核对历史与连接，保留旧库只读副本用于切换验收。切换前只允许一个可写库，失败时在恢复提交前回退。用相同用例重新测量。
4. 默认仅监听回环地址。个人远程演示通过 SSH 隧道访问，数据库和管理端点不开放公网。双机时数据库限私网应用机和授权维护来源。控制面按需出站访问智谱与指定 Git 主机，任务容器无网络、密钥或 Docker 套接字。向多人开放前完成 I07～I09 与 P01。

**可选能力**

| 场景 | 实现与验证 |
| --- | --- |
| P01 多人共享 | Netty HTTPS 与安全会话。每次操作检查角色、归属和仓库授权，验证凭据撤销与轮换 |
| P02 排障 | Actuator 仅对内部暴露。用任务号定位错误、队列等待和清理异常，手动演练恢复。需要持续告警才另接 Prometheus 与 Alertmanager |
| P03 回退 | 变更前暂停调度，手动将逻辑备份与 Git 引用和对象同批加密保存至独立位置。在隔离环境还原并校验，演练 JAR 与镜像回退 |
| P04 保留 | 长期使用再启用。终态日志和补丁可从 7 天、审计从 30 天开始试验。待验收不自动清理，模型用量未知时如实标记 |
| P05 验证 | 文件工具退出并回收后，同一名额运行独立的小型离线测试容器，额度沿用 I03。最多修正一次，仍由人验收 |
| P06 切换 | 有授权再用独立 CLI 镜像验证，限制凭据和网络。固定 SHA 重做，禁用后不影响内置任务和旧记录 |

扩展按[独立计划](plans/README.md)触发。X01 仅使用 Redis 保存短期状态，X02 通过事务内消息记录和可重发通知衔接 RabbitMQ，X03 按负载拆分控制面和执行服务并校验执行租约。三者均保留 PostgreSQL 权威记录。X04 只读子 Agent 与 X05 串行独立审查互斥，默认关闭，禁止递归，只有一名代码写入者。

### 4.1 升级的兼容性验收

- **每次迁移**在隔离的 PostgreSQL 测试库上分别验证空库、上一版本带数据升级。测试库可在同一实例中单独创建。先加列或表，再回填、校验并切换读取。兼容窗口内保留旧字段，明确旧应用退出和备份验证后才清理。禁止修改已发布迁移。发布失败先排空调度、停用新增功能，再回退配套 JAR、静态资源和执行镜像。
- **从 I01 开始保留升级样本**。同一组仓库版本 A、B，已通过、已驳回、待验收和中断任务，附事件序列、补丁摘要和旧版请求样本。I02、I03、I06 分别验证数据、执行环境和面试版升级。启用 I07、I09、P03 后再验证身份、多人版升级与回退。历史主体维持原归属。
- **分离部署前**先复用 `ExecutionRunner` 契约，按 `taskId + attempt` 拒绝旧事件和重复完成。X03 远程节点经内部 HTTPS 领取被授权的快照与执行参数，回传事件及候选补丁，独立校验与发布仍归控制面。恢复单机时先排空租约。详细证据见[计划目录](plans/README.md)。

### 4.2 企业部署的扩展条件

I06 只交付单控制面。下列场景保留接口与迁移方案，暂不分配专用服务器。后续即使增加机器，每台仍不超过 2 核 4 GB。单机与数据库分离部署均无自动故障切换。引入新能力前验证隔离、兼容与回退。

| 新需求 | 现在保留的边界 | 引入时的验证 |
| --- | --- | --- |
| 企业统一登录 | 内部主体 ID 独立于用户名和登录方式。授权始终通过 `AccessPolicy` | 增加身份提供方映射。更名、同名账号和停用不能串用历史记录或保持旧权限 |
| 多组织隔离 | 操作者、仓库和任务都用稳定 ID。所有查询经过同一权限入口 | 先把现有数据归到默认组织，再按组织限定授权、唯一键、读写、缓存、备份和事件流。完成跨组织越权测试后才能开放第二个组织 |
| 多实例控制面 | 业务状态和全局名额在 PostgreSQL，调度与 HTTP 生命周期分开 | 共享会话和撤权通知，协调调度所有权与过期代次。禁止新实例在启动时清理其他活跃实例的工作区。双实例演练故障切换、重复投递与容量上限 |
| 产物或仓库规模增大 | 用户按任务号下载，任务只持有稳定的产物与基准引用 | 后台回填到共享存储，核对摘要后切换读取。原存储保留至回退验证通过。撤权后历史下载也要失效 |

## 5. 验证与交接

I01a 前核对 Microsoft JDK、Maven、Git、Node.js、npm 与 PostgreSQL。使用容器时检查 `docker version` 两端及 `docker compose version`。Windows 若默认命中旧 Java，可按本机路径在当前会话切换。

```powershell
$env:JAVA_HOME = 'C:\Program Files\Microsoft\jdk-21.0.13.103-hotspot'
$env:Path = "$env:JAVA_HOME\bin;$env:Path"
java -version
javac -version
```

按[依赖清单](DEPENDENCIES.md)先验证前端锁与构建、数据库迁移，再执行后端测试。每个阶段保留可复现证据，区分测试替身、真实模型、远端仓库、容器及真实 CLI，写入[会话记录](iterations.md)。

## R01 业务目录与调用链

后端入口在 `server/src/main/java/io/devflow`。App 装配服务，domain 放请求、状态快照和事件。前端从 `web/src/features/tasks/Desk.vue` 按原路由选择页面，`api/index.ts` 共用会话、CSRF 和错误处理，`api/tasks.ts` 封装任务请求。

- 提交到验收。NewTask → POST /api/v1/tasks → http.Api.submit / enqueue → git.Repositories.resolve 或 retained → task.Store.create 写 tasks 与 task_events。scheduler.Runner.tick 调用 QueueStore.claim，锁定 execution_slots 后提交领取事务。Runner.run 读取固定快照，agent.BuiltinAgentAdapter 调用 model.GlmClient 和 worker.ContainerSession。容器入口为 io.devflow.worker.Worker。回收成功后 Store.settle 在同一事务发布 task_artifacts、写事件并释放名额。TaskDetail 通过 EventStream.stream 续传，ReviewApi.review 处理 POST /api/v1/tasks/{id}/review，Store.review 条件更新 tasks 并写 audit_logs。回归入口为 FlowIT、scheduler/RunnerTest、worker/IsolationIT、agent/BudgetTest。
- 撤销授权。team/Members → DELETE /api/v1/admin/repositories/{repo}/members/{id} → identity.Grants.grant，锁 users 行后删除 repository_grants 并写 audit_logs。Api.guarded 在写事务内锁同一行再复查。详情及下载复用 AccessPolicy.authorized，EventStream 逐批检查 permitted 并通过 revoked 终止空闲连接。team/Audits 经 identity.Audits 查询审计。回归入口为 FlowIT、HttpsIT 和 scripts/verify-events.mjs。
- ops.Operations 采集运行指标，ops.Retention 沿用任务锁与 Git 引用保护。重建镜像使用 scripts/build-worker.ps1，只复制 Worker 依赖的白名单类。

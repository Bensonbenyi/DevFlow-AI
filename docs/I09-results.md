<!-- 本记录区分真实模型、浏览器替身与历史复测，避免将开发机时延当作低配验收。 -->
# I09 多人工作台验收记录

2026-12-19，业务库示例与测试库编号相互独立。应用始终只绑定 127.0.0.1。**开发机完成的项目见下表，目标 2 核 4 GB Linux 单机、同局域网客户端验收仍待复测。** 对外开放前还需 [P01](plans/P01-production-access.md)。

## 真实模型与人工决定

使用 Microsoft JDK 21.0.13.1+2、内置 Agent、智谱 glm-5.3-flash、示例成员 demo_i09、目录授权。基准为 `833863724c13f70be781df658b2431a74435b307`，每项仅领取一次。以下为实际工具摘要。逐轮计时包含模型和工具处理。

| 业务任务 | 结果 | 工具顺序 | 逐轮合计 / 领取至结算 |
| --- | --- | --- | --- |
| [#5 补丁](samples/i09/5.patch) | 驳回，需补回归测试 | list_files → read_file → replace_text → finish | 7.222 s / 8.96 s |
| #6，来源 #5 | 第二轮 AGENT_FAILED，未生成补丁 | list_files 后收到无效模型结果，具体原因未细分 | 1.923 s / 3.47 s |
| [#7 补丁](samples/i09/7.patch)，来源 #5 | 人工通过 | list_files → read_file → replace_text → create_file → finish | 18.803 s / 20.76 s |

从 #5 重新提交时明确每轮只调用一个工具且不读取 Check.java。原任务保留驳回决定，失败记录也保留。两份下载件在独立副本通过 git apply --check、git apply、javac 和 java -ea Check，均输出 `4 checks passed`。#7 新增的 GreetingTest.java 另行编译，java -ea GreetingTest 的四个断言通过。下载文件 SHA-256 与数据库一致。

- #5 为 `238ddd8e3288852a08af620e987102cf979097840076a331ac989b83c44364c9`
- #7 为 `a65420ed46236fdea23465ee45b74044672f91674798139482606fd58c40d273`

## 验收矩阵

| 编号 | 结果与证据 |
| --- | --- |
| AC01 | FlowIT.permissions 覆盖未登录 401、跨成员读写、SSE、两种 Diff、取消、重做和验收 403。Chrome 验证管理员和成员切换后旧任务隔离。 |
| AC02 | lifecycle 覆盖请求校验、并发幂等 200/201、内容冲突 409、仅一次启动。 |
| AC03 | 全局单名额，测试库 #431 → #432 → #433，前两项进入待验收后交接分别为 1023、1026 ms。另测管理员 #457、成员 #459、管理员 #460 按序领取，交接 1029、1030 ms。 |
| AC04 | 本地和模拟远端前移，真实 Docker 隔离，原基准不漂移。真实 GitHub 临时分支前移与认证失败沿用 [I03 记录](iterations.md#i03-results) #138～140，本轮未改远端测试分支。另用 PublicGitIT 从 GitHub 的 octocat/Hello-World 只读抓取 master，测试库 #475 固定 7fd1a60b01f91b314f59955a4e4d4e80d8edf11d。模型为替身，下载补丁验证通过。 |
| AC05 | Chrome #446 在第 8 条断开 10 秒，再刷新。30 条日志按序去重，另有 11 次短订阅和 5 个并行心跳。 |
| AC06 | cancelRace 覆盖等待任务重复取消、零代次，后续可继续领取。实库 #458 队首连续取消两次，代次仍为零。 |
| AC07 | 延迟回收时名额仍占用，迟到成功无产物。模型尚未返回动作时取消，订阅停止。AgentTest.streamProtocol 只下发工具参数开头，取消后才补发剩余分片，未触发文件工具或重新请求。 |
| AC08 | 五秒真实截止时间、无改动、不可取基准分别得到 TIMEOUT、NO_CHANGES、PREPARE_FAILED。#473 在产物插入后注入失败，事务回滚并记 ARTIFACT_FAILED。#474 强停工具进程后记 AGENT_FAILED。两次均释放名额。 |
| AC09 | verify-restart.ps1 在新临时库构造断电现场，两个独立 JVM 启动。残留容器和目录回收，旧执行 INTERRUPTED，下一项领取一次，待验收补丁不变，STOPPING 的取消原因保留。未在真实模型生成中切断宿主电源。 |
| AC10 | #428 暂存删除、已提交改动、未暂存改动、新增文件都出现在下载件，忽略构建产物。在干净副本应用后核对文件。 |
| AC11 | 超限、二进制标志、模拟密钥触发 DIFF_BLOCKED。日志正文限 2 MiB，截断一次。Chrome #450 检查 HTML 纯文本显示。 |
| AC12 | 空白驳回被拒。成员与管理员并发验收只有一份成功，409 携带已提交结论。 |
| AC13 | 见上方真实调用。共发起三项任务，其中两项成功交付，包含一次失败重做。 |
| AC14 | 停用关闭已有 SSE，管理员代取消，恢复后旧会话仍失效，重新登录可查。管理页可按任务、操作者、时间查询。成员审计接口 403。 |
| AC15 | AgentTest、DirectoryTest、FlowIT 覆盖重读纠错、越界、12 轮上限、无效流和模拟认证错误。 |

## 升级与访问边界

独立空库与带已验收任务、事件和补丁的 V2 夹具均迁移至 V8。脚本对比原字段、全部旧事件、补丁和意见。同名 local 成员不能访问旧任务。业务库 #1 升级后仍为单文件、ACCEPTED、8 条事件，基准为上述示例 SHA，补丁摘要与 [M01 样本](samples/i01/m01.patch) 一致。#4 仍保留目录范围和 18 条事件。没有把旧记录分配给 admin。

## 三分钟本机负载

Windows 上的 Spring 测试进程可见 2 个处理器，堆上限 256 MiB，R2DBC 池最多 4 条连接。Docker Desktop Linux 引擎 12 个 CPU、约 7.6 GiB。PostgreSQL 和单任务容器各限 512 MiB。Chrome 三个隔离的登录上下文使用回环地址。任务容器处于已准备状态，每秒由控制面替身写入一条编号日志。另有开发实例及短时恢复测试共用主机。

| 测项 | 样本与结果 |
| --- | --- |
| 列表 | 每 5 秒每人一次，共 108 次，P95 为 19 ms，全部报告执行中 1/1 |
| 日志 | #427，180 条按序到达，写入前时间戳至浏览器 DOM 更新后下一帧，P95 为 484 ms |
| 线程和连接 | 每秒一个探针。Netty 事件循环投递 P95 为 191 µs，R2DBC 获取并归还连接 P95 为 772 µs，含调用开销 |
| 内存 | 任务 cgroup 峰值 46,837,760 字节。负载期间抽样的 JVM 进程峰值工作集约 290 MiB，数据库容器抽样最高 116 MiB，Windows 最低可用约 1.23 GiB。D 盘余量约 866 GiB。没有观察到 OOM |

负载实测达到本机时延目标。没有验证同局域网客户端，也没有限制整台机器到 2 核 4 GB。不得把本表作为该规格的验收结论。未使用第二台数据库服务器。

## 构建与复核

前端 npm ci、类型检查、4 个 Vitest 和构建通过。完整 verify 通过 19 个单测、19 个集成测试，常规验证跳过两个可选云端场景。另行运行 PublicGitIT 与补充的 FlowIT.lifecycle、failureSettlement 共 3 项通过，扩展分片取消后复跑 AgentTest 的 9 项也通过。I07 依赖基线核对 172 项一致。本机本轮执行镜像 ID 为 65d67e7e6c9c16666f118ba4f3c8064d1f8947494f1b32c8d4cc0a78ef14b322。完成后测试库活跃或等待任务 0，名额占用 0，Docker 带 devflow.instance 标签的残留容器 0。

## 复现

参考[部署步骤](../README.md)和[五分钟演示](DEMO.md)。运行以下命令需要 Chrome，完整测试会在测试库添加合成任务和测试账号。恢复脚本单独建库并清理。

```powershell
.\scripts\setup.ps1
npm.cmd install --prefix .local/i05 playwright-core@1.66.1 --no-save
$env:I05_BROWSER='1'
$env:I09_LOAD='1'
.\scripts\verify.ps1
Remove-Item Env:I05_BROWSER,Env:I09_LOAD
. .\scripts\env.ps1
.\mvnw.cmd -B -ntp -f server/pom.xml verify "-DpublicGit=true" "-Dit.test=PublicGitIT,FlowIT#failureSettlement+lifecycle"
.\scripts\verify-restart.ps1
```

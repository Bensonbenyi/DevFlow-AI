# I01 · 本机单文件闭环

[I01 实测记录](../iterations.md#i01-results) · [升级样本](../samples/i01/README.md) · [计划目录](README.md) · [技术设计](../TECHNICAL.md) · [依赖版本](../DEPENDENCIES.md) · [PRD](../PRD.md) M01～M04

**依次完成 I01a、I01b、I01c。** 一人通过 Vue 页面选择受信仓库和一个文件，查看自研 Agent 的操作和 Diff，下载补丁并验收。后续阶段沿用本次的工程、接口、数据库和升级样本。

| 步骤 | 可演示结果 | 明确边界 |
| --- | --- | --- |
| [I01a 工程与数据基础](I01a-foundation.md) | 在本机打开 Vue 页面，读取受信配置，空库可迁移、事务可回滚 | 交付工程、基础表和 API 规则，尚无真实改码 |
| [I01b 本地与云端任务](I01b-repositories.md) | 两类仓库固化 SHA，测试替身写事件，用户能重连和回放 | 单名额，浏览器关闭不停止执行 |
| [I01c 真实改码与验收](I01c-agent-review.md) | Spring AI 调智谱读写，交付补丁并做人工决定 | 自研工具循环，只改一个文件，不运行仓库命令 |

MVP 从一开始使用 Microsoft OpenJDK 21、WebFlux、Vue 3 + TypeScript + Vite、PostgreSQL / R2DBC 和 Spring AI。仅绑定本机回环地址，固定身份 `local`。数据库可由 Compose 或本机服务提供。暂缓多人账号、等待队列、逐任务容器和外部 CLI。 以[低配部署预算](../TECHNICAL.md)准备工程。MVP 后沿用同一名额进入 FIFO，完成 [I06 演示验收](I06-lifecycle.md)即可用于求职。

## MVP 总验收

- [x] M01 · 智谱 `glm-5.3-flash` 实际修改 `Greeting.java`，思考始终开启。补丁通过 `git apply --check`，手动应用后空值、空串和纯空格均返回 `Hello, guest!`，Alice 仍返回 `Hello, Alice!`。
- [x] M02 · 通过和驳回各一项。空白驳回、重复验收被拒。重启后能查结论和补丁，源仓库、远端分支和本地原有改动不变。
- [x] M03 · 忙时返回 `409`。越界、空改动、超限、超时、重启均有明确结果。无可下载半成品，清理后可再次提交。
- [x] M04 · 只启用 `builtin` 即可启动，替身复用执行、事件与验收契约。分别提供本地和真实云端仓库的证据。抓取失败不创建任务，未知 Agent、任意地址和覆盖思考参数均被拒绝。

2026-12-19 已通过 M01～M04。[真实模型任务 #1](../samples/i01/m01-task.json) · [事件回放](../samples/i01/m01.sse) · [补丁](../samples/i01/m01.patch)。保留已脱敏的升级样本和[会话记录](../iterations.md)。任一必要联调缺失则保持待验收，完成后进入 [I02](I02-durable-queue.md)。

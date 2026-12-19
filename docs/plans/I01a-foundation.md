# I01a · 工程与数据基础

[I01 实测记录](../iterations.md#i01-results) · [升级样本](../samples/i01/README.md) · [计划目录](README.md) · [技术设计](../TECHNICAL.md) · [依赖版本](../DEPENDENCIES.md) · [PRD](../PRD.md) §2、§3、§8

前置 新项目　｜　初估 中　｜　[MVP 总计划](I01-local-mvp.md)

**打开本机页面即可看到允许的仓库、分支、内置 Agent、默认模型和思考状态。** 首次提交前先验证工程、数据库和接口能一起工作。

## 开发步骤

1. 用 Microsoft OpenJDK 21.0.13.1+2、Maven 3.9.16、Git 2.56.1 及固定 Node.js / npm 建立根目录 Wrapper、`server/` 与 `web/`。按[参考 POM](../baseline/pom.xml)取 I01 八项依赖，加入打包及集成测试插件。用[前端声明](../baseline/web/package.json)和[锁文件](../baseline/web/package-lock.json)建 Vue + TypeScript 项目，配置 Vite 代理和同源发布。
2. 提供本地服务或 Compose 启动 PostgreSQL 17.12 的步骤。分离迁移与运行账号，Flyway 建 `tasks`、`task_events`、`task_artifacts` 和一个 `execution_slots` 名额。落实请求唯一性、代次、事件序号、版本号和验收约束。用真实独立库做集成测试。
3. 定义版本化 `/api/v1` 请求、响应、错误与事件样本。实现响应式 `GET /options`、固定 `local` 身份和仓库白名单。页面只展示配置，禁止回传凭据或原始路径。禁用关闭思考的配置。建立 `greeting-demo` 的版本 A、B 及四个独立断言。
4. 将建库、前端类型检查、单元测试、打包、后端验证和依赖比对写入启动说明。服务只绑定回环地址，浏览器写请求限同源。 按[技术设计 §4](../TECHNICAL.md)提供 2 核 4 GB 单机配置示例，R2DBC 初始 1 条连接、上限 4 条。前后端构建与演示分开。

## 验收标准

- [x] 在现有 Windows 开发机执行 `npm ci`、`vue-tsc --noEmit`、Vitest、Vite 构建和 Maven `clean verify`。启动 JAR 后同源 Vue 页面能读取选项，无需另起 Node.js 服务。
- [x] 记录一次 JAR 和数据库同机空闲时的内存与磁盘用量，见[会话记录](../iterations.md#i01-results)。该采样仅用于后续对照。
- [ ] 在无既有构建缓存的全新环境复现前后端构建、迁移和启动。现有开发机的回归未覆盖此项。
- [x] WebTestClient 核对响应字段、版本、身份来源与脱敏。StepVerifier 验证 R2DBC 事务中注入异常后任务和事件一起回滚。空库迁移成功，再次迁移不重复建表。
- [x] 业务只用 R2DBC，服务端运行在 Reactor Netty。数据库失联不生成虚假的本地记录。保留第一版接口样本和迁移记录。

下一步进入 [I01b](I01b-repositories.md)，此时尚未验收真实模型。 将命令、证据和未完成项写入[会话记录](../iterations.md)。

# DevFlow-AI 依赖版本清单

[技术设计](TECHNICAL.md) · [产品需求](PRD.md) · [执行计划](plans/README.md) · [验证记录](iterations.md)

> 2026-12-18 · 与技术基线 v2.1 配套。版本已在临时工程核对，业务验收留给对应阶段。产品工程从 [I01a](plans/I01a-foundation.md) 创建。

## 1. 如何使用这份基线

**面试版从 I01a 到 I06 只用 I01 依赖组合。** 每台服务器最多 2 核 4 GB。按[单机预算](TECHNICAL.md)部署预构建的 JAR、Vue 静态资源、PostgreSQL 17、Git 和 I03 起的单任务 Docker 容器。Node.js、npm、Maven 用于构建与迁移。运行期无需独立前端、GPU、外部 CLI、Redis、RabbitMQ、Prometheus 或 Alertmanager。此轮调整交付范围，沿用已有锁文件、镜像摘要与依赖树。

| 文件 | 用途 |
| --- | --- |
| [Maven 参考 POM](baseline/pom.xml) | 固定父工程、BOM、依赖和独立迁移插件。I01a 取默认组合并更换产品坐标，后续按表加入已启用项 |
| [全部 Maven 坐标与作用域](baseline/maven-dependencies.tsv) | 208 条去重坐标，含 classifier、版本、直接 / 传递关系和六组有效 Scope。横线表示该组合未引入 |
| [依赖树校验工具](baseline/check-tree.mjs) | 使用本机 Node.js 比较 Maven JSON 与选定列。发现新增、丢失、版本、Scope、类型或直接关系变化时退出非零 |
| [前端包声明](baseline/web/package.json) · [前端锁文件](baseline/web/package-lock.json) | I01a 成对复制到 `web/`。锁住 8 个直接包和依赖图，含不同平台的可选包。示例文件只提供构建清单，Vue 源码和 Vite 配置由 I01a 交付 |

使用 [Spring Boot 4.2.1 父工程](https://repo.maven.apache.org/maven2/org/springframework/boot/spring-boot-dependencies/4.2.1/spring-boot-dependencies-4.2.1.pom)，设置 `java.version=21`，导入 [Spring AI BOM 2.1.1](https://repo.maven.apache.org/maven2/org/springframework/ai/spring-ai-bom/2.1.1/spring-ai-bom-2.1.1.pom)。变量和依赖版本由这两个清单统一管理。固定版本升级时保留旧锁、差异、回归结果及回退版本，禁止将快照、版本区间和浮动标签作为发布基线。

## 2. 后端与迁移

### 2.1 产品直接依赖

| 首次使用 | Maven 坐标 | 解析版本 | Scope |
| --- | --- | --- | --- |
| I01a 起，贯穿 MVP | `org.springframework.boot:spring-boot-starter-webflux` | `4.2.1` | compile |
| I01a 起，贯穿 MVP | `org.springframework.boot:spring-boot-starter-validation` | `4.2.1` | compile |
| I01a 起，贯穿 MVP | `org.springframework.boot:spring-boot-starter-data-r2dbc` | `4.2.1` | compile |
| I01a 起，贯穿 MVP | `org.postgresql:r2dbc-postgresql` | `1.1.3.RELEASE` | runtime |
| I01a 起，贯穿 MVP | `org.springframework.ai:spring-ai-openai` | `2.1.1` | compile |
| I01a 起，贯穿 MVP | `org.springframework.boot:spring-boot-starter-webflux-test` | `4.2.1` | test |
| I01a 起，贯穿 MVP | `org.springframework.boot:spring-boot-starter-data-r2dbc-test` | `4.2.1` | test |
| I01a 起，贯穿 MVP | `io.projectreactor:reactor-test` | `3.9.1` | test |
| I07 账号 | `org.springframework.boot:spring-boot-starter-security` | `4.2.1` | compile |
| I07 账号 | `org.springframework.boot:spring-boot-starter-security-test` | `4.2.1` | test |
| P02 选做 | `org.springframework.boot:spring-boot-starter-actuator` | `4.2.1` | compile |
| P02 选做 | `io.micrometer:micrometer-registry-prometheus` | `1.18.1` | runtime |
| X01 按需 | `org.springframework.boot:spring-boot-starter-session-data-redis` | `4.2.1` | compile |
| X01 按需 | `org.springframework.boot:spring-boot-starter-data-redis-reactive` | `4.2.1` | compile |
| X02 按需 | `org.springframework.boot:spring-boot-starter-amqp` | `4.2.1` | compile |

- I01a 即固定全套基础依赖。I01c 首次启用 Spring AI，使用 `OpenAiChatModel.stream` 和智谱兼容协议，手动注册模型和工具定义。默认 `glm-5.3-flash`，强制 `thinking.type=enabled`，见[模型契约](TECHNICAL.md)。该 ID 不代表不可变的服务端快照，联调要记录返回的实际模型标识和时间。
- WebFlux 7.1.1、Reactor Core / Test 3.9.1、Reactor Netty 1.4.1、Netty 4.2.22.Final。R2DBC SPI 1.0.0.RELEASE、Pool 1.0.2.RELEASE。Web 端 JSON 使用 `tools.jackson` 3.1.9，SDK 依赖的 Jackson 2 系列按解析结果保留。JUnit Jupiter 6.1.3、Mockito 5.24.0、AssertJ 3.27.7、SLF4J 2.0.20、Logback 1.6.8。
- `spring-jdbc` 和 `tomcat-embed-el` 是传递库。业务访问只使用 R2DBC，Web 服务器为 Reactor Netty。不得引入 Servlet Web Starter、JDBC 连接池或在请求链中使用同步数据库访问。
- I07 使用 Spring Security 7.2.1 响应式过滤链。P02 使用 Actuator 和 Micrometer 1.18.1。X01 用 Spring Session 4.2.0、响应式 Redis 与 Lettuce 7.8.0.RELEASE，核查传递包 `redis-authx-core:0.1.1-beta2` 后再启用。X02 使用 Spring AMQP 4.2.1 / Qpid ProtonJ2 1.4.0，限于消息适配器，阻塞调用须隔离。X03～X05 复用已有接口和依赖。

### 2.2 构建工具和迁移边界

| 项目 | 版本 |
| --- | --- |
| Apache Maven / Maven Wrapper | 3.9.16 / 3.3.4 |
| `org.springframework.boot:spring-boot-maven-plugin` | 4.2.1，创建应用时加入 |
| `maven-wrapper-plugin`、`maven-dependency-plugin` | 3.3.4、3.11.0 |
| `maven-clean-plugin`、`maven-resources-plugin` | 3.5.0、3.5.0 |
| `maven-compiler-plugin`、`maven-jar-plugin` | 3.16.0、3.5.1 |
| `maven-surefire-plugin`、`maven-failsafe-plugin` | 3.6.1、3.6.1 |
| `org.flywaydb:flyway-maven-plugin` | 12.11.0，独立 Maven 进程显式执行 |
| 仅 Flyway 插件依赖 | `org.flywaydb:flyway-database-postgresql:12.11.0`、`org.postgresql:postgresql:42.7.15` |

未写 groupId 的插件属于 `org.apache.maven.plugins`。应用测试和运行类路径不包含迁移插件的数据库驱动。部署时使用[独立迁移命令](https://documentation.red-gate.com/flyway/reference/usage/maven-goal)，按环境提供 `FLYWAY_URL`（JDBC）、`FLYWAY_USER`、`FLYWAY_PASSWORD`，迁移进程退出即撤销该组凭据。应用进程只注入 `SPRING_R2DBC_URL`（`r2dbc:postgresql://…`）、`SPRING_R2DBC_USERNAME` 与 `SPRING_R2DBC_PASSWORD`，使用独立的低权限运行账号。

## 3. Vue 工具链

Node.js 24.15.0、[npm 11.12.1](https://registry.npmjs.org/npm/11.12.1)。前端在构建阶段用 [npm ci](https://docs.npmjs.com/cli/v11/commands/npm-ci/) 校验锁文件，运行阶段由 WebFlux 提供同源静态资源。

| 包 | 固定版本 | 用途 |
| --- | --- | --- |
| `vue` / `vue-router` | 3.5.48 / 5.7.5 | 组件、路由和任务深链接 |
| `typescript` / `vue-tsc` | 6.0.3 / 3.4.3 | 严格类型检查，含 Vue 单文件组件 |
| `vite` / `@vitejs/plugin-vue` | 8.4.4 / 6.1.2 | 开发代理、编译和静态资源打包 |
| `@types/node` / `vitest` | 24.19.5 / 5.1.2 | 构建配置类型和前端测试 |
| `playwright-core` | 1.66.1 | I05 可选 Chrome 验收，单独安装到 `.local/i05`，不打入前端产物 |

实测 TypeScript 7.1.2 会使当前 `vue-tsc` 读取 `./lib/tsc` 失败。固定 6.0.3 后严格依赖解析、类型检查、Vitest 和构建均通过。升级前同时复测四项。

## 4. 工具与镜像校验

Microsoft Build of OpenJDK 21.0.13.1+2 LTS 统一用于开发、构建、验证和执行。发行包中的 `-1` 是打包修订号。Windows 本机可沿用已安装的 Microsoft JDK，确认 `java`、`javac` 和 Maven 使用同一目录。

| 工具 | 文件 | SHA-256 |
| --- | --- | --- |
| Windows x64 JDK | [microsoft-jdk-21.0.13.1-1-windows-x64.zip](https://aka.ms/download-jdk/microsoft-jdk-21.0.13.1-1-windows-x64.zip) | [`206e1fff36e6651cf3317901f185b66e755b4a4cbac916260b3595444deb5452`](https://aka.ms/download-jdk/microsoft-jdk-21.0.13.1-1-windows-x64.zip.sha256sum.txt) |
| Linux x64 JDK | [microsoft-jdk-21.0.13.1-1-linux-x64.tar.gz](https://aka.ms/download-jdk/microsoft-jdk-21.0.13.1-1-linux-x64.tar.gz) | [`db216ae5c3a06bbaa0753a3ee538398da41ff6b44037f71c27a20bc4521733b7`](https://aka.ms/download-jdk/microsoft-jdk-21.0.13.1-1-linux-x64.tar.gz.sha256sum.txt) |
| Node Windows | `node-v24.15.0-win-x64.zip` | `cc5149eabd53779ce1e7bdc5401643622d0c7e6800ade18928a767e940bb0e62` |
| Node Linux | `node-v24.15.0-linux-x64.tar.xz` | `472655581fb851559730c48763e0c9d3bc25975c59d518003fc0849d3e4ba0f6` |
| Maven 分发包 | `apache-maven-3.9.16-bin.zip` | `5af3b743dd8b876b5c45da33b676251e5f1687712644abb4ee519ca56e1d89ce` |
| Git Linux 源码 | `git-2.56.1.tar.xz` | `f0b0bf89264b9bd2e1c640363e7529643989da76281600473c50745cd34a607f` |

核对 [Microsoft 发行清单](https://learn.microsoft.com/java/openjdk/download#openjdk-21)、[Node 校验表](https://nodejs.org/dist/v24.15.0/SHASUMS256.txt)、[Maven 分发目录](https://repo.maven.apache.org/maven2/org/apache/maven/apache-maven/3.9.16/)与 [Git 校验表](https://mirrors.edge.kernel.org/pub/software/scm/git/sha256sums.asc)。Windows 用 [Git 2.56.1.windows.1](https://github.com/git-for-windows/git/releases/tag/v2.56.1.windows.1)。Wrapper 配置写入上述 Maven 分发包的 `distributionSha256Sum`。

固定 `linux/amd64`，Docker Engine / CLI 29.10.2，Compose 5.8.1。镜像使用 `仓库:标签@sha256:摘要`。已查询镜像清单。Microsoft 的 amd64 子清单为 `sha256:d819d6ed36246d520057ac3cf7a386bf3a03181a1860b211b192e7d1fdf26571`。I03 实测 Microsoft JDK 与 javac 均为 21.0.13.1。基础镜像未带 Git，[构建脚本](../scripts/build-worker.ps1)校验上表源码，由 [Dockerfile](../server/Dockerfile) 编译离线 Git 2.56.1。自建镜像摘要见 [I03 验收](iterations.md#i03-results)。

| 引入 | 镜像与标签 | 镜像索引摘要 |
| --- | --- | --- |
| I01a | [postgres:17.12-bookworm](https://hub.docker.com/v2/repositories/library/postgres/tags/17.12-bookworm) | `sha256:d37cf83f425854e3332fe14def56d7f1562ee512fe7b7888b9754e3b62d32a85` |
| I03 | [mcr.microsoft.com/openjdk/jdk:21-ubuntu](https://learn.microsoft.com/java/openjdk/containers) | `sha256:4a7054bb929f97b1ba73bda10cbd3d3b51904936b3388303832022af618d4e60` |
| P02 持续告警选配 | [prom/prometheus:v3.13.7](https://hub.docker.com/v2/repositories/prom/prometheus/tags/v3.13.7) | `sha256:51c6c8c4b7866c76507995b1a16559e32ea8e96a75f77aba60d681ff40a973b9` |
| P02 持续告警选配 | [prom/alertmanager:v0.35.1](https://hub.docker.com/v2/repositories/prom/alertmanager/tags/v0.35.1) | `sha256:4e3d029e69c7f61dd53a2b31a3dc427a2b81736cffca185c0854075e07969e36` |
| X01 | [redis:8.6.10-trixie](https://hub.docker.com/v2/repositories/library/redis/tags/8.6.10-trixie) | `sha256:4c41cbb77010dfba6ef03ec6c76c031f898cc4e619c9223860deb1ccf8a13728` |
| X02 | [rabbitmq:4.4.2](https://hub.docker.com/v2/repositories/library/rabbitmq/tags/4.4.2) | `sha256:adbc4978c0a963c7318bae4ba862473c9ed50d0383c647d27ee22de5af5e13e8` |

P06 按需提取官方 Linux x64 发行包中的原生可执行程序。构建时先校验包完整性，再固定安装路径并核对 `--version`，运行时不在线自更新。外部 CLI 的 npm 发行包与 Vue 构建依赖分开。

| 适配器 | 平台发行包 | npm 元数据中的 integrity |
| --- | --- | --- |
| Codex CLI | [@openai/codex@0.179.0-linux-x64](https://registry.npmjs.org/@openai%2fcodex/0.179.0-linux-x64) | `sha512-4+3scHuHLyLkwveuIEifTvBeNJq+P66Y1S/e/b6DhJ07egobs0yjfLqDt4eLgrKHqGjjZOZGPC7D6ExlGWBMqA==` |
| Claude Code | [@anthropic-ai/claude-code-linux-x64@2.1.352](https://registry.npmjs.org/@anthropic-ai%2fclaude-code-linux-x64/2.1.352) | `sha512-vQxyky4iTGbBPk9U8I4LGM7TR7M2pqfxhuMtGp5naZCjBB6nPeCOs61EgMmPrcGwq89/Q9EjNnOV9U1rCVWzBQ==` |

## 5. 重现和验证

下表是临时 Maven 工程实际解析的组合，直接依赖计入总数。I01a～I06 使用默认列。I07～I09 与 P01 使用 I07 列。P02、X01、X02 仅在选择对应组合时引入。P03～P06 和 X03～X05 沿用已有应用依赖。参考组合列出额外传递依赖，不要求同时部署这些服务。

| 校验列 | 激活的 Maven profiles | 直接 | 含测试与传递依赖 |
| --- | --- | ---: | ---: |
| I01 | 默认 | 8 | 163 |
| I07 | I07 | 10 | 172 |
| P02 | I07,P02 | 12 | 187 |
| X01 | I07,P02,X01 | 14 | 200 |
| X02 | I07,P02,X02 | 13 | 195 |
| All | I07,P02,X01,X02 | 15 | 208 |

在仓库根目录核验参考 POM。开工前使用 Maven 3.9.16，I01a 提交 Wrapper 后可替换为 `.\mvnw.cmd`。例如验证 I01 以及含所有扩展的组合。

```powershell
mvn -B -ntp -f docs/baseline/pom.xml dependency:tree "-DoutputType=json" "-DoutputFile=target/tree.json"
node docs/baseline/check-tree.mjs I01 docs/baseline/target/tree.json
mvn -B -ntp -f docs/baseline/pom.xml "-PI07,P02,X01,X02" dependency:tree "-DoutputType=json" "-DoutputFile=target/tree.json"
node docs/baseline/check-tree.mjs All docs/baseline/target/tree.json
```

产品工程建好后，从根目录运行以下步骤。在 CI 将迁移与业务测试分成两个独立进程，指向同一专用测试库，分别提供所需凭据。构建 Web 资源后再打包服务端。每一步必须成功才能继续。

```powershell
npm --prefix web ci
npm --prefix web run typecheck
npm --prefix web test
npm --prefix web run build
.\mvnw.cmd -B -ntp -f server/pom.xml flyway:migrate flyway:validate
.\mvnw.cmd -B -ntp -f server/pom.xml clean verify
.\mvnw.cmd -B -ntp -f server/pom.xml dependency:tree "-DoutputType=json" "-DoutputFile=target/tree.json"
node docs/baseline/check-tree.mjs All server/target/tree.json
```

当前应用构建使用 All 列，Redis 会话仓库和 AMQP 适配器默认关闭。不要把独立参考工程的产物当成应用交付。真实模型、仓库、容器和负载需要各自的验收证据。

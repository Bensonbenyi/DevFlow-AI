<!-- 说明如何用留存的真实结果演示，并从空白示例独立复现完整任务。 -->
# DevFlow AI 五分钟体验

按 [README](../README.md) 完成部署。在当前开发机打开 [工作台](http://127.0.0.1:8080/)。管理员名为 admin，初始密码取本机 .local/admin.env 的等号后内容。业务库中已有的演示账号 demo_i09 使用本机 .local/demo_i09.env 里的随机密码。新部署需自行创建成员，不会预置任务或演示账号。

## 先体验已有结果，无需调用模型

| 时间 | 操作 | 可以核对的结果 |
| --- | --- | --- |
| 第 1 分钟 | 管理员打开[任务中心](http://127.0.0.1:8080/#/tasks)，看全部历史、待我验收和团队队列 | 队列按全局名额调度，历史记录保留，空闲时队列为空 |
| 第 2 分钟 | 打开[任务 5](http://127.0.0.1:8080/#/5)，展开补丁，点击复制重做但暂不提交 | 首份补丁只改问候逻辑，驳回意见要求补测试，重做可编辑说明与验收条件 |
| 第 3 分钟 | 打开[任务 6](http://127.0.0.1:8080/#/6) 和[任务 7](http://127.0.0.1:8080/#/7) | 一次模型失败被保留。成功重做有独立任务号，SHA 与原任务相同，新增 GreetingTest.java |
| 第 4 分钟 | 下载第二份补丁，按下节验证 | 两个测试程序均通过。验收只记录人工结论，示例源仓库仍然保留缺陷 |
| 第 5 分钟 | 在[团队管理](http://127.0.0.1:8080/#/admin)按任务号 5 查询，随后换普通成员登录 | 可查提交、下载、驳回及关联重做。按 7 查询通过记录。其他成员不能直接打开详情或审计 |

## 自己提交一次真实任务

管理员在团队管理创建成员甲、乙。用不同浏览器配置文件分别登录，普通标签页会共享会话。不要停用正在使用的管理员。以下步骤将示例文件和输入发送到智谱，消耗模型额度。实际耗时取决于模型。

1. 甲选 greeting-demo、main、**项目目录**。两次都需要这一范围，单文件重做无法新增测试。标题写「修复访客问候」。说明写「只修改 Greeting.java 中的 hello 方法，保留方法签名，用 Java 21 String.isBlank() 判断空白。不要改动其他文件，暂时不新增测试。」验收条件写「null、空串和纯空格返回 Hello, guest!，Alice 返回 Hello, Alice!」。
2. 提交后保存任务号。任务中心显示一个执行名额。乙在团队队列只能看摘要，打开甲的任务号应被拒绝。执行中刷新可回放事件。短暂断网后恢复会按序号续传。要演示排队取消，可在前项运行时再提交两项，取消第一项等待任务。每个开始执行的真实任务可能产生费用。
3. 甲下载第一份补丁，确认只修改实现后选择驳回，填写「需补回归测试」。点击复制重做，保留原条件并增加「新增 GreetingTest.java，包含四个明确断言」。说明可用「每轮只调用一个工具。列目录后只读 Greeting.java，保留签名，使用 isBlank 修复 hello 的访客问候。新建 GreetingTest.java，使用 main 和 assert 独立覆盖四组输入，不依赖第三方库。Check.java 保持不变。为文件和方法提供中文注释。」
4. 检查新任务的来源和 SHA、逐轮工具输出、两份 Diff。失败时先查原因，修正描述后可从原任务再试。下载新补丁，人工检查代码后在独立副本验证。以下命令使用当前开发机 #7 的本地下载件，新任务请替换补丁路径和基准 SHA。其他机器可以直接使用仓库里的 docs/samples/i09/7.patch。

```powershell
$patch = (Resolve-Path .local/i09-7.patch).Path
$copy = ".local/check-$([guid]::NewGuid().ToString('N'))"
git clone --no-local -c core.autocrlf=false .local/greeting-demo $copy
Push-Location $copy
try {
    git checkout --detach 833863724c13f70be781df658b2431a74435b307
    git apply --check $patch
    if ($LASTEXITCODE) { throw 'Patch does not match' }
    git apply $patch
    javac -encoding UTF-8 Greeting.java Check.java GreetingTest.java
    java -ea Check
    java -ea GreetingTest
} finally { Pop-Location }
```

5. 手工验证后通过并记录意见。管理员按新旧编号查询审计。若演示停用，在甲订阅运行日志期间停用甲，观察旧会话失效，管理员可代为取消。恢复甲后需要重新登录。

[验收结果与测试拓扑](I09-results.md) · [自动化脚本](../scripts/verify.ps1)

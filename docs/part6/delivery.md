# 交付演示与验收

下方是 Part 6 的章节与协议演示。当前五项验收见[运行与演示](../run-and-demo.md)，使用隔离环境，不默认授权真实模型调用。

## 四分钟演示

在独立开发环境准备桌面浏览器、空书架测试账号和已配置的模型服务。使用仓库[《夜的图书馆》](../../frontend/public/night-library.epub)，不需要演示账号脚本、Part 5 页面、联网工具或实验路由。现场模型返回及索引时间不固定，可预先用第二个测试账号导入同书备用。

| 时间 | 操作 | 核对点 |
|---|---|---|
| 0:00–0:45 | 从空书架首页打开示例，或上传同一 EPUB；等待解析完成 | 文件走正常上传；能打开书不等于索引已就绪。未就绪时不要演示问答，必要时切换预热账号 |
| 0:45–1:30 | 读第一章《夜间的书架》，记下登记簿扉页“只记问题，不记答案。”；翻到第二章《记忆的索引》 | 保持“已读防剧透”，不勾选联网。选中“林舟”提问人物身份 |
| 1:30–2:20 | 查看短答，打开可用的原文依据，回到原阅读位置，继续追问登记簿 | 用第一章“夜班管理员林舟”人工核对。若证据不足，展示实际提示，不宣称命中；继续追问不重发首问 |
| 2:20–3:00 | 在伴读抽屉切换“本章回顾”，输入“登记簿为什么让人想起过去？”并回顾整章 | 这是显式整章操作。网络面板只看路径及事件名：books/.../chat/stream 返回 answer，前一条 agent/stream 返回 content |
| 3:00–4:00 | 重新打开会话回看，再展示下方专属浏览器测试或其本次运行记录 | 中断后先用同号查已提交结果；409 不并发，410 后读者主动重新生成才换号。区分测试桩和真实回答，不现场停服务 |

演示时隐藏 Authorization、API Key、提示词和其他读者数据。诊断见[对账手册](operations.md)，流程见[架构图](architecture.md)。

## 独立验证

使用 Node 24、JDK 21 和可运行 Testcontainers 的 Docker。不要启动正式 Compose，不挂载已有数据卷；Playwright 让自身的 webServer 独占空闲端口，不复用已有进程。在 frontend 下执行：

```powershell
npm ci
npm test
node --test ../eval/agent/report.test.mjs
npm run build
$env:E2E_PORT = "15316"
$env:E2E_REUSE_SERVER = "false"
npm run test:e2e -- e2e/stream-contract.spec.ts --workers=1
```

Windows 默认 Edge，Linux CI 使用 Playwright Chromium。专属浏览器测试拦截 /api/ 下全部请求并使用仓库 EPUB。传输层定向复查可用 npm test -- eventStream agentApi chatApi chapterApi reviewApi。现有章节 API 用例也在 reviewApi.spec.ts。

后端定向回归用临时 PostgreSQL 和模拟模型。旧助手的记忆检索可能绕过 planner mock，因此不要沿用个人或生产模型环境。可在单独终端启动仅监听回环的本地嵌入桩（示例端口需空闲；完成后 Ctrl+C）：

```javascript
// 在 node REPL 中执行。仅用于协议测试，不提供检索质量信号。
require('node:http').createServer((req, res) => {
  let raw = ''
  req.on('data', bytes => raw += bytes)
  req.on('end', () => {
    if (!req.url.endsWith('/embeddings')) return res.writeHead(503).end()
    const input = JSON.parse(raw).input
    const data = [].concat(input).map((_, index) => ({
      index, object: 'embedding', embedding: Array(1536).fill(0.01)
    }))
    res.setHeader('Content-Type', 'application/json')
    res.end(JSON.stringify({ object: 'list', data, model: 'text-embedding-3-small',
      usage: { prompt_tokens: 1, total_tokens: 1 } }))
  })
}).listen(15326, '127.0.0.1')
```

在新的 PowerShell 终端进入 backend，显式指向桩；对话由测试替身提供，不启用 live eval：

```powershell
$env:OPENAI_API_KEY = $env:EMBEDDING_API_KEY = "mock"
$env:OPENAI_BASE_URL = $env:EMBEDDING_BASE_URL = "http://127.0.0.1:15326"
$tests = @(
  "AgentActionProposalIntegrationTest", "AgentSseStreamTest", "AgentTraceApiIntegrationTest",
  "AgentTraceQueryServiceTest", "AgentUsageMigrationTest", "AiBudgetGuardTest",
  "AiGatewayIntegrationTest", "AiGatewayServiceTest", "AssistantAgentTest", "AssistantIntegrationTest",
  "ChapterStreamContextTest", "ChatSessionPersistenceIntegrationTest", "ChatStreamControllerIntegrationTest",
  "GroundedChatControllerIntegrationTest", "GroundedChatStreamServiceImplTest", "InterruptedUsageContractTest",
  "LegacyPlannerContextTest", "LegacyStreamContractIntegrationTest", "ReadingAgentStreamIntegrationTest",
  "SpringAiStreamingAnswerGeneratorTest", "TokenUsageEstimatorAndPricingTest"
)
.\mvnw.cmd -B test "-Dtest=$($tests -join ',')"
```

[CI](../../.github/workflows/ci.yml) 对 PR 和 main 推送运行完整 Maven 测试（含 PGroonga 测试镜像）、前端单测、评测报告脚本测试、类型检查与构建，以及模拟 API 的 Playwright 全套。新增用例遵循自动发现规则，不改 CI，不跳过检查。定向回归不能替代全套 CI，也不是模型效果评测或压力测试。

## Part 6 历史回退说明

下述步骤只针对当时的传输改动，新版本发布按[回滚与复核](../rollback.md)执行。

- 前端只合并读取器，不引入自动重试、字段迁移或新服务端依赖。异常时回退前端传输提交，恢复两条原读取路径；保留浏览器契约测试。
- 后端沿用既有数据库和 URL；先停止向有问题的版本分发新流，等待在途请求结算，分组件回退网关或整体回退到基线构建。诊断依赖共享流适配器，按提交逆序回退。无需回滚迁移、清表或重放模型。
- 旧版本存在旧助手重复执行及取消后悬挂的风险，回退期间避免自动重发。先按 requestId 查询会话；主链已提交就复用结果，不因未收到 done 而换号，不重复执行确认操作。

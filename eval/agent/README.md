# 阅读 Agent 链路回放

与 [检索评测](../README.md) 不同，这组测试关心的是：给定相同的模型动作，服务端是否按范围执行、把正确的证据交给模型、过滤引用并保留待确认提案。它不测模型自己能否选对工具。

## 运行

需要 JDK 21 和可用的 Docker。在仓库根目录打开 PowerShell：

```powershell
cd backend
.\mvnw.cmd "-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline" test
Get-Content -Raw -Encoding utf8 target/agent-replay.json | ConvertFrom-Json | Format-Table
```

Linux/macOS 在 `backend` 下运行 `./mvnw '-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline' test`。常规 Maven 测试也包含这组用例。报告只在全组执行成功时写入 `backend/target/agent-replay.json`，不要用上次运行的报告判断失败批次。

测试使用独立 PostgreSQL 容器、真实应用迁移、测试用户以及两本从仓库 demo 改编的短文本。A 为《夜间图书馆》，B 为《慢读》。刻意在 A 的同章后半和后续章节各放一处可检测的标记。测试直接写入切片，跳过 EPUB 解析；原文工具只走 FIRST_MENTION 精确查询，不依赖向量质量。ChatModel 与 EmbeddingClient 均由测试替代，无需个人 API Key。

## 用例约定

[cases.jsonl](cases.jsonl) 每行一个场景。固定 4 道选句、8 道人物、8 道两书对比、6 道范围、4 道兼容与动作。扩充题集时同步更新用例总数和基线版本。

- `level / hint / selection / question` 是请求输入。默认锁书 A；LIBRARY 不锁书。`previousLevel / history` 通过同会话前置请求建立历史，前置请求不计入本题调用量。
- `rounds` 是脚本模型的动作。外层按决策轮顺序，内层为同轮并行请求。默认工具为 search_passages，默认目标 A。无动作直接回复，否则结束决策后流式回复 `answer`，最后一个引用标记刻意拆开。
- `sources` 是必须在最终引用摘要中出现的短句；`missingBook` 不得被引用；`forbidden` 不得出现在模型输入和 SSE；`reject` 不得出现在 SSE。`action` 是唯一允许产生的提案类型，缺省不允许提案。
- `knownGap` 仅记录指定场景既有的模型输入或引用缺口，实际复现时写入报告的 `gap`。不要求漏洞永远存在。新增越界、错误引用、缺失来源、未授权动作会使测试失败。修复后删除相应例外并验证。

## 指标边界

- `calls / streams` 是服务实际请求脚本 ChatModel 的同步和流式次数。`toolCalls` 是 SSE context 里的引擎计数，可能含被拒的工具请求，不代表数据库查询次数。
- `evidence / hydrated / evidenceTokens` 分别是范围内登记数、最终装配数、装配器估算的证据 Token，不是供应商结算用量。
- `firstModelTextMs` 是 MockMvc 提交到脚本模型首次提供回答文本，`elapsedMs` 到拿到完整 SSE。两者都受测试机和 JVM 预热影响，不是用户首字延迟。脚本模型没有实际计费数据。
- 这里的回放通过率不是任务成功率。真实模型对照实验需另外固定模型、语料和提示词版本，记录真实流式首字、用量、费用，并人工核验观点与支撑原文；不得用脚本答案替代。

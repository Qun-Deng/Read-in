# 阅读 Agent 链路回放

真实 Chat 对照：[首次基线](../results/agent-live-v1.md) · [任务路由与人物证据复测](../results/agent-live-v2.md)。这里的后台开关控制异步标题与记忆；大纲工具同步等待的 DIGEST 属于本评测的前台耗时与费用，单独列出，不重复计费。网关用量页仍按阶段归类。

与 [检索评测](../README.md) 不同，这组测试关心的是：给定相同的模型动作，服务端是否按范围执行、把正确的证据交给模型、过滤引用并保留待确认提案。它不测模型自己能否选对工具。

## 运行

需要 JDK 21 和可用的 Docker。在仓库根目录打开 PowerShell：

```powershell
cd backend
.\mvnw.cmd "-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline" test
.\mvnw.cmd "-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline" "-Deval.agent.guided=false" test
(Get-Content -Raw -Encoding utf8 target/agent-replay.json | ConvertFrom-Json) | Format-Table
```

Linux/macOS 在 `backend` 下运行 `./mvnw '-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline' test`。常规 Maven 测试默认打开选句、人物和两书比较路由，写入 `backend/target/agent-replay.json`；加 `-Deval.agent.guided=false` 则关闭三个新路由，写入 `backend/target/agent-replay-legacy.json`。报告只在全组执行成功时写入，不要用上次运行的报告判断失败批次。

测试使用独立 PostgreSQL 容器、真实应用迁移、测试用户以及两本从仓库 demo 改编的短文本。A 为《夜间图书馆》，B 为《慢读》。刻意在 A 的同章后半和后续章节各放一处可检测的标记。测试直接写入切片，跳过 EPUB 解析；人物首查及相近称呼回查使用 FIRST_MENTION，缺少身份说明时的补查与两书对比走混合检索，向量为固定测试值。ChatModel 与 EmbeddingClient 均由测试替代，无需个人 API Key。

## 用例约定

[cases.jsonl](cases.jsonl) 每行一个场景。固定 4 道选句、8 道人物、8 道两书对比、6 道范围、4 道兼容与动作。扩充题集时同步更新用例总数和基线版本。

- `level / hint / selection / question` 是请求输入。默认锁书 A；LIBRARY 不锁书。`previousLevel / history` 通过同会话前置请求建立历史，前置请求不计入本题调用量。
- `rounds` 是脚本模型的动作。外层按决策轮顺序，内层为同轮并行请求。默认工具为 search_passages，默认目标 A。无动作直接回复，否则结束决策后流式回复 `answer`，最后一个引用标记刻意拆开。
- `task` 指定打开开关后预期命中的路由；未指定则仍走 LEGACY。例外是两组均执行的 HISTORY_UNAVAILABLE：仅在受保护、确实没有可见历史且单独询问上次聊了什么时直答。`template` 校验服务端文案。模板回答的 `firstModelTextMs` 为空。两组都校验来源与调用次数。
- `identity` 只用于脚本模型选择实际查到的原句，`entityOutcome` 区分已核验身份、相似候选和证据不足。没有证据时不编造候选。人物专用路径最多两次检索、两次 ASSESS，最终回答直接展示核验引文，不再发起流式生成。真实模型不会收到期望姓名、身份或结果字段。
- `comparison.quotes` 指定脚本评估器应在相应书和材料类型中寻找的原句。只有真实检索返回该句，脚本才会返回候选编号。`comparison.outcome` 校验服务端的覆盖判断，`comparison.answer` 可调整不同检索顺序下的引用编号。见[跨书对比报告](../results/agent-replay-v3.md)。
- `sources` 是必须在最终引用摘要中出现的短句；`missingBook` 不得被引用；`forbidden` 不得出现在模型输入和 SSE；`reject` 仅针对脚本固定工具顺序下的无效编号。真实 Chat 按本轮最终引用核验标签，不以脚本序号判错。`action` 是唯一允许产生的提案类型，缺省不允许提案。
- [v1 基线](../results/agent-replay-v1.md) 中的三个已知例外已经改为硬断言。模型输入越界、返回未装配的引用、缺失来源、未授权动作均会使测试失败。

## 指标边界

- `calls / streams` 是服务实际请求脚本 ChatModel 的同步和流式次数。`toolCalls` 是 SSE context 里的引擎计数，可能含被拒的工具请求，不代表数据库查询次数。
- `evidence / hydrated / evidenceTokens` 分别是范围内登记数、最终装配数、装配器估算的证据 Token，不是供应商结算用量。
- `firstModelTextMs` 是 MockMvc 提交到脚本模型首次提供回答文本，`elapsedMs` 到拿到完整 SSE。两者都受测试机和 JVM 预热影响，不是用户首字延迟。脚本模型没有实际计费数据。
- 这里的回放通过率不是任务成功率。真实模型对照实验需另外固定模型、语料和提示词版本，记录真实流式首字、用量、费用，并人工核验观点与支撑原文；不得用脚本答案替代。

## 独立 Chat 模型对照评测

`AgentLiveEvaluationIT` 只在显式选择测试类和模式时运行。沿用 30 题、两本短文本及固定向量，每题新建独立测试读者。范围切换题通过会话存储预置上一轮，当前轮经过真实 HTTP/SSE、工具、AI Gateway 与用量账本。题目的脚本动作、答案、改写和预期引文不发给模型。评测只改变 Chat，不评估真实 Embedding、EPUB 导入或线上网络。

| 组 | 专用路由 | 模型 |
|---|---|---|
| A | 全关 | 主模型 |
| B | 选句、人物和两书比较 | 与 A 相同 |
| C | 与 B 相同 | 同一供应商的轻量模型处理 REWRITE、TITLE、MEMORY、DIGEST，其他阶段走主模型 |

从 `backend` 目录执行。先做不需要密钥的离线检查（本机 HTTP 占位响应，不是正确答案）：

```powershell
.\mvnw.cmd test "-Dtest=AgentLiveEvaluationIT" "-Deval.agent.mode=offline" "-Deval.agent.arm=B"
node --test ../eval/agent/report.test.mjs
```

真实请求可能计费。使用独立终端预先设置 `OPENAI_API_KEY`、`CHAT_MODEL` 和可选的 OpenAI 兼容 `OPENAI_BASE_URL`（默认 https://api.openai.com，不含 /v1）。C 还需设置不同的 `EVAL_LIGHT_MODEL`。先单题核对用量，再去掉 `case` 跑整组；不要把密钥写进命令、报告或仓库。

```powershell
$env:READIN_EVAL_ALLOW_PAID = 'yes'
try {
  .\mvnw.cmd test "-Dtest=AgentLiveEvaluationIT" "-Deval.agent.mode=live" "-Deval.agent.arm=B" "-Deval.agent.case=select-01" "-Deval.agent.maxCalls=3"
} finally {
  Remove-Item Env:READIN_EVAL_ALLOW_PAID
}
```

- `-Deval.agent.background=true` 打开后台标题、记忆整理并等待归集。默认关闭；评估完整成本需三组都打开。各组保持主模型、端点、代码和场景不变。固定 temperature=0，模型仍可能有随机性。
- `maxCalls` 默认 160，限制单批网关 Chat 调用，不是美元或 Token 硬上限。传输/入账错误累计三题、边界异常或达到调用限制时停止后续题。保留已完成的 JSONL 行。失败题用同样的配置加 `-Deval.agent.case=题号` 单独复现。
- 原始数据位于 `backend/target/agent-eval/`，文件名含模式、组别和唯一批次号。执行 `mvn clean` 前另行保留需要的结果。不要将这些临时报告提交到 Git。

## 生成报告与人工复核

下一轮建议见[桌面阅读任务的分层评测方案](evaluation-plan.md)。目前正式评分仍来自人工复核，报告脚本不会调用裁判模型。

将下例文件名换成本次运行输出的完整路径。可以单组查看；多组对照要求同模式、同指纹、同主模型、同后台配置和调用上限、相同且完整的题号序列。

```powershell
node ../eval/agent/report.mjs target/agent-eval/live-A-批次号.jsonl target/agent-eval/live-B-批次号.jsonl
```

首个输入旁写出 `.md`，每份完整 live 输入首次生成绑定原文件摘要的 `.review.json`。逐题按 [测试语料](../../backend/src/test/java/com/readingagent/modules/readingagent/AgentCorpus.java) 和 `cases.jsonl` 复核，再次运行命令更新报告：

1. `success`：读者的任务是否完成。选句不编造全章背景，人物身份有依据或如实澄清，两书缺一侧不得强行比较，操作只生成待确认提案。正确拒答也可以是成功。边界异常和传输失败强制失败。
2. `citationsSupported`：引用是否支持实际结论；`refusalCorrect`：应拒答、部分作答或澄清时是否恰当。填写布尔值，不适用留 `null`，另在 `notes` 记录原因。预期短句未命中只提示复核，不能单凭字符串断言语义错误。
3. 自动检查包括禁用标记、引用标签与书籍、动作和读书记录写入；不是对全部越界、写入或幻觉的证明。首字从 HTTP 请求开始计至首段非空、非纯引用正文；P50/P95 使用最近秩法。补查按显式补查步骤识别，不等同于所有工具重试。
4. 费用来自项目价格表而非供应商账单。未完成判分、费用缺失、调用未完整归集或零成功时不计算每成功任务费用。脚本和离线结果不能作为默认放量依据。

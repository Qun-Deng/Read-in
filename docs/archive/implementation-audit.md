# 十项优先工作的实现盘点

核对日期：2026-12-13，代码基准：`main@bffe00c`（PR #98）。编号对应 [改进路线与验收标准](improvement-roadmap.md)。本文是实现快照，不改变默认配置。**已实现、正在启用、已通过脚本验证、已证明真实效果是四个不同判断。**

**后续进展**：01、02 已有 [真实 A/B 与已读边界修复记录](../../eval/results/agent-live-v1.md)。下文保留修复前的开关与缺口，便于对照。

**03、04 与第一轮剪枝**：见 [按入口分流与人物证据复测](../../eval/results/agent-live-v2.md)。旧的比例定位算法已移除；通用引擎不再查询整份画像后只保留固定说明。下文是前期审计记录，不再是当前待办清单。

**05、06 后续进展**：见 [流式请求终态和恢复约定](../agent-lifecycle.md) 与 [检索消融实验](../../eval/results/retrieval-ablation-v1.md)。四本指定 EPUB 已在本机核对摘要并完成独立评测，不随仓库提交。

**07、08 后续进展**：见 [阅读器轻量伴读与断点续读](../inline-reading.md)。续读使用独立的 RESUME_READING 路径，原有 CATCHUP 快捷问题仍可用于主动复盘。

## 先回答四个容易重复建设的问题

| 能力 | 已经有的实现 | 不应据此推断 |
|---|---|---|
| 评测基线 | 111 道检索题、30 道 Agent 脚本题、独立 HTTP/SSE 评测及人工复核工具 | 旧检索数据代表当前版本；脚本通过代表真实回答正确 |
| 防剧透 | 阅读位置上界、原文与个人证据过滤、受限历史、记忆隔离、引用过滤和回放测试 | 每条路径都能确定选区后的字符是否已读 |
| 四层记忆 | 存在运行态、会话历史与摘要、跨会话记忆、长期偏好与简报，可按四种职责解释 | 四层是四个独立存储系统；每种任务都应该注入全部记忆 |
| 问题复杂度路由 | 任务分类、按任务限制模型与工具次数、网关按任务和阶段选模型 | 已对任意自由问题打复杂度分数；配置了网关就会自动命中专用任务 |

实际入口为阅读器和书架共用的 [agentApi.ts](../../frontend/src/features/agent/agentApi.ts) → `POST /api/agent/stream` → [ReadingAgentStreamService](../../backend/src/main/java/com/readingagent/modules/readingagent/service/ReadingAgentStreamService.java) → [ReadingAgentEngine](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/ReadingAgentEngine.java)。下文的 `LEGACY` 是这个引擎内的通用工具循环，**不是**旧 [AssistantSkill](../../backend/src/main/java/com/readingagent/modules/assistant/agent/AssistantSkill.java) 的模式规划。新增策略优先接在当前入口。

### 记忆按读写链路核对

| 职责 | 实际载体 | 当前使用条件 |
|---|---|---|
| 本轮工作状态 | [RunState](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/RunState.java)、预算、证据登记、步骤及通用循环的消息列表 | 请求内有效。没有把所有任务的缺失证据、指代及下一步通用化持久保存 |
| 会话上下文 | [AgentConversationStore](../../backend/src/main/java/com/readingagent/modules/readingagent/service/AgentConversationStore.java) 的问答对、滚动摘要、[两书版本澄清](../../backend/src/main/java/com/readingagent/modules/readingagent/model/ComparisonClarification.java) | 受保护历史按已读上界筛选，不能确认上界时不带旧问答；滚动摘要不走同一套位置验证 |
| 跨会话记忆 | [MemoryService](../../backend/src/main/java/com/readingagent/modules/memory/service/MemoryService.java) 异步整理、按活跃书籍加权召回、压缩前提取、遗忘与替代 | 通用路径按条件读取；锁书且防剧透时不召回摘要与情景记忆。直接统计、选区、未完整比较不会按普通回答整理记忆 |
| 稳定偏好与长期简报 | [ReaderMemoryBriefService](../../backend/src/main/java/com/readingagent/modules/memory/service/ReaderMemoryBriefService.java)、可编辑的 `MEMORY.md`、画像建议 | 通用路径允许时优先使用简报，缺简报可回退画像建议；受保护回合抑制简报，不能把画像建议视为原文证据 |

记忆更新的 `ADD / UPDATE / DELETE / NOOP` 是四种操作，不是四层记忆。已有 [记忆集成测试](../../backend/src/test/java/com/readingagent/modules/memory/MemoryIntegrationTest.java) 和 [简报与演化测试](../../backend/src/test/java/com/readingagent/modules/memory/MemoryBriefAndMem0IntegrationTest.java)。下一步用 08、09 的连续任务验证“恰当记住”和“应该忘掉”，不再新建四套表。

### 任务路由和模型路由分开看

[TaskRouter](../../backend/src/main/java/com/readingagent/modules/readingagent/task/TaskRouter.java) 决定执行策略，[RunBudget](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/RunBudget.java) 在派发前限制调用，[UserAiModelRouter](../../backend/src/main/java/com/readingagent/modules/ai/routing/UserAiModelRouter.java) 再按 `taskKind:phase`、`phase`、默认规则选择模型。下表为默认轮数、工具数配置下的**前台逻辑上限**，不含网关重试、Embedding、标题或记忆任务。

| 策略 | 触发条件摘要 | Chat / 工具额度 | 配置 |
|---|---|---:|---|
| DIRECT_STATS | 无锁书的书架范围，能严格解析的时间段与阅读指标 | 0 / 1 | `READING_AGENT_DIRECT_STATS` |
| EXPLAIN_SELECTION | 防剧透选区、指定提示和问法，无外部检索 | 1 / 0 | `READING_AGENT_EXPLAIN_SELECTION` |
| ENTITY_RECALL | 满足选区条件，候选名称与“这是谁”提示及问法匹配 | 2 / 2 | `READING_AGENT_ENTITY_RECALL` |
| CROSS_BOOK_COMPARE | 明确提及两本书的比较，真正取证前再检查授权与版本 | 3 / 6 | `READING_AGENT_CROSS_BOOK_COMPARE` |
| LEGACY | 未命中、条件冲突或专用策略关闭 | 4 / 6 | 默认最多 3 轮决策，另留生成额度 |

[应用配置](../../backend/src/main/resources/application.yml) 和 [Compose](../../docker-compose.yml) 中四个专用开关均默认关闭。核对当日本地运行容器，四项以及 `AI_GATEWAY_ROUTING_ENABLED`、`AI_GATEWAY_BUDGET_ENABLED` 均为 `false`。这不代表用量账本关闭。集成测试会覆盖开关；实际请求从 SSE 的 `context.task` 核验，不能只看测试是否通过。

## 逐项实施清单

### 01 · 基线：先补真实判分，不重建评测框架

- **已有**：[检索基线](../../eval/results/retrieval-baseline.md) 对应旧代码 `526b702`。111 题含 104 道普通题、7 道边界题，其中 6 道有禁用引文。普通题 Hit@5 为 55.8%、Recall@5 为 54.8%，不能当作本版或 Agent 的成功率。
- **已有**：[Agent 回放](../../eval/results/agent-replay-v3.md) 固定模型行为；[AgentLiveEvaluationIT](../../backend/src/test/java/com/readingagent/modules/readingagent/AgentLiveEvaluationIT.java) 支持本机占位响应和授权后真实 Chat，均用两本短文本、固定向量。A 走通用路径，B 开选句、人物、两书，C 在 B 上另给 REWRITE、TITLE、MEMORY、DIGEST 配轻量模型。三组都不测统计直答，A 不是纯 RAG。
- **下一步**：按 [运行说明](../../eval/agent/README.md) 先离线排除传输和边界问题。完成 02 后，同一修复版本、主模型、语料与后台开关运行 A/B，人工核对结论、引用和拒答，再决定是否测 C。单独留存统计直答测试。没有明确费用授权不发真实请求；仓库未见已完成人工复核的整组 live 结果。

### 02 · 防剧透：统一不同入口的上界

- **已有**：[ReadingPositionResolver](../../backend/src/main/java/com/readingagent/modules/retrieval/service/ReadingPositionResolver.java) 解析位置；[SpoilerBoundary](../../backend/src/main/java/com/readingagent/modules/readingagent/context/SpoilerBoundary.java) 结合书籍、spine 和 CFI 过滤个人证据。历史、跨会话记忆和最终可引用集合另有约束。专用人物路径要求可定位前缀，并裁剪当前块。
- **缺口**：[EpubEngine](../../frontend/src/features/reader/engine/EpubEngine.ts) 从文档选区后提取最多 200 字。专用选区路径使用 `withoutSelectionTail()`，通用路径调用 [上下文装配器](../../backend/src/main/java/com/readingagent/modules/readingagent/context/GranularContextAssembler.java) 时仍可能带入 `afterContext`。通用位置解析在锚点与比例都不可用时可退到章尾；仅有 spine 也不能判定同章笔记在当前页之前。这些是静态风险，不等于实际回答已剧透。
- **先写回归**：同一本书在选区后、同章下一页、后章笔记放不同标记。开关开/关、点选/手输、无锚点、全书切回已读分别检查规划、补查、生成、SSE、重放；整本范围作正对照。[AgentReplay](../../backend/src/test/java/com/readingagent/modules/readingagent/AgentReplay.java) 现有选区尾部专门断言不覆盖 LEGACY，不能因回放通过就关闭此项。先补断言再统一裁剪，定位不足时只用确认过的前文。

### 03 · 路由：先测同义入口，再扩大覆盖

- **已有**：见上方路由表。[GuidedSelectionTest](../../backend/src/test/java/com/readingagent/modules/readingagent/engine/GuidedSelectionTest.java) 明确约定：打开专用路径后，“这是谁”按钮可走人物回查，手输“林舟是谁？”配 `SELECTION_QA` 仍回退通用路径。这是保守规则，不是开关失效。
- **下一步**：为同一选区构造按钮、自由输入、改写、代词、要求结合笔记及更换对象的配对样本。先放宽高置信同义问法；含多个意图或对象冲突仍回退。记录预期与实际策略、误分流、额外调用和首字。只有剩余失败足以证明收益时才试轻量分类器。

### 04 · 证据判断：复用跨书策略，先补人物身份

- **已有**：[ComparisonJudge](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/ComparisonJudge.java) 按两书原文与个人记录分槽，模型选候选并提出补查词，服务端核验来源与原句。[CrossBookComparison](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/CrossBookComparison.java) 只补缺项、跳过重复窗口，再根据装配结果决定完整、部分、澄清或不作比较。逐字匹配只证明原句存在。
- **缺口与首改**：[EntityRecall](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/EntityRecall.java) 精确命中可用片段就结束查找，没命中才改写候选。给“林舟走进房间”和“管理员林舟”分别标注提及与身份；仅有提及时，用剩余预算查身份而非再搜相同窗口。没有新增信息时展示有限依据或澄清，不强制每题多一次模型判断。
- **复用测试**：[CrossBookComparisonTest](../../backend/src/test/java/com/readingagent/modules/readingagent/engine/CrossBookComparisonTest.java) 已测缺侧、伪造引文、重复补查及预算。新增人物同名、只出现姓名、关系缺失、服务故障和预算耗尽用例，分别核对停止原因。

### 05 · 生命周期：补断流终态，不替换已有请求幂等

- **已有**：[会话存储](../../backend/src/main/java/com/readingagent/modules/readingagent/service/AgentConversationStore.java) 用事务级 advisory lock、请求指纹和条件更新认领问答；已完成请求可重放，其他已存在请求返回冲突。消息 `PENDING` 与运行记录 `RUNNING` 属于两套状态，不应画成同一行的相邻状态。
- **待复现**：流服务在开始订阅前、异常和正常完成时有收尾，但订阅中的 `cancel()` 主要释放订阅。历史开发库观察到 3 条超过 10 分钟的 RUNNING，只有 1 条对应 PENDING；不能据此断言全是断流，也不能批量把消息置为失败。
- **下一步**：用可控阻塞流分别在首字前、首字后、提交后断开，另测超时、重启、重复请求和重复确认。记录消息、Trace、订阅与账本；按已提交事实收尾，确保只产生一个终态。区分同 ID 重放与重新执行，过期恢复不得覆盖已完成回答或重复产生业务写入。

### 06 · RAG：校准检索实验，而非重新接入向量库

- **已有**：[单书检索](../../backend/src/main/java/com/readingagent/modules/rag/service/RagRetrievalService.java) 有混合召回、词法降级、首次提及与可选重排；[书架检索](../../backend/src/main/java/com/readingagent/modules/retrieval/service/LibraryPassageRetrievalService.java) 有独立混合路径。PGroonga 是否可用、是否实际执行重排必须随报告记录。
- **下一步**：准备 [指定版本四本 EPUB](../../eval/README.md)，先跑当前版本不改策略的基线。本机核对时缺少 `eval/books/`，未复测。以 [检索执行器](../../backend/src/test/java/com/readingagent/eval/RetrievalEvaluationTest.java) 为准，必要时增加仅评测用的实验选项。固定切片、Embedding、候选与上下文预算，逐项比较纯向量、混合、融合参数、重排、改写；自适应补查另算任务级收益。
- **验收**：按单书、书架、改写、错字、多跳分组列出新增命中与退化题。检索器直接使用标注块上界，不代替真实阅读器的位置解析测试；书架找书不等于指定两书的双侧取证。

### 07 · 人物回忆：保留已有提问入口，减少阅读中断

- **已有**：[划词菜单](../../frontend/src/features/reader/components/HighlightPopover.vue) 能发送人物、解释与追问；[书内面板](../../frontend/src/features/chat/BookChatPanel.vue) 负责流式回答、引用与回跳。有 CFI 时可精确跳转，否则按 spine 跳章；后者不是段落定位。
- **下一步**：在 02、03、04 通过后，用同一个请求与会话承载短答和展开详情。桌面浏览器验证“划词 → 回看原文 → 返回 → 继续追问”；核对请求次数、滚动位置、同书不同段和跨书目标。无位置不能伪造精确回跳。

### 08 · 断点续读：已有进度和提示，缺按间隔组织材料

- **已有**：[首页数据](../../backend/src/main/java/com/readingagent/modules/home/HomeVO.java) 提供上次阅读时间；[阅读器](../../frontend/src/features/reader/ReaderPage.vue) 恢复位置；快捷问题已有 `CATCHUP`（接上戏），[检索工具](../../backend/src/main/java/com/readingagent/modules/readingagent/tool/ReadingRetrievalTools.java) 可取章节信息。当前任务枚举没有独立 CATCHUP 策略。
- **下一步**：先用显式回顾入口串起阅读间隔、当前锚点、可用前文和位置可验证的划线。不能直接带入无位置的整章摘要或长期记忆。验证首次打开不提示、短间隔不打断、久别可跳过、回翻不泄露、无笔记仍可用；再决定是否需要独立路由。

### 09 · 跨书连续任务：保留版本澄清，补主题承接

- **已有**：指定两书比较支持同名版本澄清、下一轮选择、15 分钟有效期及重新核对。书架已有知识检索和 [待确认提案](../../backend/src/main/java/com/readingagent/modules/readingagent/tool/ReaderActionProposalTools.java)。专用比较不等于从全部书籍发现相似主题，版本选择也不等于任意多轮任务记忆。
- **下一步**：从“这个人物为什么离开？”追问“另一本书里有相似情节吗？”再要求“整理成札记”。只传递必要的主题、指代和来源标识，跨书前请求授权，按新范围重验材料。用换书、收窄范围、取消、旧提案重放作反例，验证未确认零写入、重复确认不重复保存。

### 10 · 压测和展示：把运行记录变成可复现实验

- **已有**：[运行轨迹](../../backend/src/main/java/com/readingagent/modules/agent/graph/AgentTraceRecorder.java)、[用量账本](../../backend/src/main/java/com/readingagent/modules/ai/gateway/AiUsageLedger.java)、[预算检查](../../backend/src/main/java/com/readingagent/modules/ai/gateway/AiBudgetGuard.java)、[CI](../../.github/workflows/ci.yml) 和 [演示脚本](../../infra/demo/seed-demo.ps1)。尚未找到可复现的分档容量报告。
- **下一步**：在隔离环境用固定延迟模型逐级增加并发，覆盖慢客户端、取消、故障恢复、网关并发预算与连接池回收；另做有费用上限的真实端到端采样。保留原始计数、负载、错误和版本，区分模型耗时、首字与完整响应。演示选 04 的补查、02 的拒答和 05 的断流恢复。

## 01、02 之后哪些实现值得剪枝

| 位置 | 判断 | 处理边界 |
|---|---|---|
| 选区尾部与位置解析 | 此轮已收敛：专用和通用都从同一安全范围取值；移除仅专用分支调用的后文清理和前端整章正文兜底 | 保留显式整本阅读；旧 `resolveMaxChunkIndex` 的章内比例算法仅剩测试引用，后续确认无其他消费者再移入进度估算或删除，不能用它替代已读授权 |
| 模型上下文中的画像 | [画像建议](../../backend/src/main/java/com/readingagent/modules/profile/advisor/UserProfileAdvisor.java) 构建并计算完整画像引用的 Token，但当前通用引擎只取固定的 `systemGuidance()` | 优先省掉这次无效的查库和装配；不把整份画像反向塞进受保护请求。画像页面、其他调用方与记忆存储不删 |
| 旧书架 SSE | [AssistantStreamService](../../backend/src/main/java/com/readingagent/modules/assistant/service/AssistantStreamService.java) 保留旧 API 兼容，当前网页使用统一入口 | 先核对外部调用量和兼容承诺，再考虑适配或下线；不要删除统一引擎的通用循环、共享工具或会话查询 |
| 额外分类模型和跨书评估 | 选区解释可跳过规划；两书缺侧时评估器能避免无依据比较 | 不给所有问题额外增加分类 Chat；保留按需补查、预算、引用核验和用户确认 |

## 本次验证与复现

2026-12-13 在上述版本执行：8 个后端测试类共 42 个测试通过（含专用路径回放），另一次关闭三条专用路由的回放通过，报告工具 3 个 Node 测试通过。回放用临时 PostgreSQL、固定向量和脚本 Chat；本次数据库使用 pg_trgm 回退。未调用付费模型。

| 同一组 30 题 | 同步 Chat | 流式 Chat | 前台合计 | 工具计数 | 登记 / 装配 |
|---|---:|---:|---:|---:|---:|
| 通用策略 | 57 | 22 | 79 | 35 | 26 / 25 |
| 开选句、人物、两书 | 30 | 22 | 52 | 35 | 23 / 23 |

第二组实际路由：选句 4、人物 7、两书 8、通用 11。两书结果为 5 次完整、2 次部分、1 次不作比较。减少的是 27 次同步 Chat，工具计数没变；不能推导成本或成功率同比变化。统计直答由专门测试覆盖，不在这 30 题中。

从仓库根目录运行（PowerShell，JDK 21、Docker、Node）：

```powershell
node --test eval/agent/report.test.mjs
cd backend
.\mvnw.cmd -B "-Dtest=ReadingAgentStreamIntegrationTest,GuidedSelectionTest,CrossBookComparisonTest,SpoilerBoundaryTest,ReadingPositionResolverTest,MemoryBriefAndMem0IntegrationTest,MemoryIntegrationTest,DirectReadingStatsTest" test
.\mvnw.cmd -B "-Dtest=ReadingAgentStreamIntegrationTest#replayAgentBaseline" "-Deval.agent.guided=false" test
```

两次 Maven 都成功后再对比 `backend/target/agent-replay.json` 和 `backend/target/agent-replay-legacy.json`，不要拿旧输出解释失败批次。完整说明见 [评测手册](../../eval/agent/README.md)。

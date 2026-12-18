# Read-in 阅读 Agent 重构方案

状态：设计提案，不是已上线能力。目标入口为阅读器和书架当前共用的 `POST /api/agent/stream`。保留 Spring AI、Java 21、原有 SSE 和提案确认协议。第一版不改前端协议、不拆服务、不引入第二个 Agent 框架。

## 1. 先把两个任务做实

**读者在书中选中一个名字，问“他是谁？”** 不要求读者提供书名和页码，不查个人图谱，不偷看后文。找得到就展示当前理解及前文出处；只能证明出现过，就展示那一处，不编身份。目标是减少读者离开正文的时间。

**读者在书架问“比较《甲》和《乙》对离别的描写，结合我的笔记。”** 只找到甲和一堆笔记不算成功。系统要知道缺的是乙的原文，定向补查；仍然缺失则明确提供单侧材料，不输出貌似完整的对比。这是展示 Agent 根据观察改变行动的主案例。

第一版暂不追求覆盖所有自由提问。其余任务保持现有工具循环，但共用范围、引用和预算保护。不要重写旧版 `assistant/agent/AssistantSkill` 来做新主链。

## 2. 当前代码从哪里切入

下文 Java 路径均相对于 [modules](../../backend/src/main/java/com/readingagent/modules/)。

| 现有位置 | 保留 | 修改 |
|---|---|---|
| [ReadingAgentStreamService](../../backend/src/main/java/com/readingagent/modules/readingagent/service/ReadingAgentStreamService.java) | 会话、SSE、回放、持久化、Trace | 传入取消与截止信号；流式、完结、持久化统一使用同一份可引证据快照 |
| [ReadingAgentEngine](../../backend/src/main/java/com/readingagent/modules/readingagent/engine/ReadingAgentEngine.java) | 对外入口、现有通用循环作为兼容路径 | 把范围解析、工具批执行、任务策略分离；路由放在召回记忆及首次模型请求之前 |
| [ScopeAwareToolBinder](../../backend/src/main/java/com/readingagent/modules/readingagent/tool/ScopeAwareToolBinder.java) | 服务端白名单、工具定义稳定排序 | 每轮只绑定一次，模型可见列表和实际执行表来自同一份快照；任务策略只能取子集 |
| [ReadingRetrievalTools](../../backend/src/main/java/com/readingagent/modules/readingagent/tool/ReadingRetrievalTools.java) | 原文检索、按书限定、首次提及 | 提取返回结构化结果的共享查询方法；原生 Tool 负责将结果转成卡片，不让程序解析英文提示语 |
| [EvidenceRegistry](../../backend/src/main/java/com/readingagent/modules/readingagent/context/EvidenceRegistry.java) | 证据去重、标签、原文与卡片分层 | 增加调用与证据的对应关系；按请求顺序合并并行结果，不以线程完成顺序分配优先级 |
| [GranularContextAssembler](../../backend/src/main/java/com/readingagent/modules/readingagent/context/GranularContextAssembler.java) | 作用域模板、分书配额、Token 估算 | 先放各项必需证据，再放笔记和补充材料；装配后复核覆盖，不以检索命中数代替最终覆盖 |

## 3. 把权限、任务、决策分开

每轮只创建一个不可变 `ResolvedScope`。它回答“允许看什么”；`TaskSpec` 回答“需要证明什么”；`RunState` 记录“已知什么、还可以做什么”。画像、语气偏好和历史不是书证，也不能扩大范围。

建议只在 `readingagent` 包内增加小型类型。以下是契约草图，不要求为每个名词建立接口、Spring Bean 或数据库表。

```java
record TaskSpec(TaskKind kind, List<Need> needs, Route route) {}
record Need(String id, Source source, long bookId, String topic, boolean required) {}
record Observation(String callId, Outcome outcome, List<String> labels, long elapsedMs) {}
record Assessment(Map<String, List<String>> support, List<String> missing,
                  List<String> conflicts, Next next, String reasonCode) {}

enum Route { DIRECT, GUIDED, LEGACY }
enum Outcome { HIT, EMPTY, UNAVAILABLE, DENIED, TIMEOUT }
enum Next { SEARCH, REFINE, ANSWER, PARTIAL, CLARIFY, ABSTAIN, CANCEL }
```

- `RunState` 是本次请求内存对象：任务、已验证范围、已执行调用指纹、观察记录、证据库、剩余预算、截止时间。由编排线程单写；并行工具仅返回局部结果。标签先按调用局部 ID 归档，合并后再映射到全局标签。
- `TaskRouter` 先用已有入口、选区和明确条件判断。不要给所有请求新增一次分类 LLM。提示和问题冲突、复杂混合意图、无法稳定解释时，走兼容路径；明确要求比较但对象有歧义时先澄清。
- `EvidencePolicy` 用 Java 判断书籍、来源、范围、覆盖和预算。复杂语义再让模型判断“这段是否支持该主题”，只接受已提供的证据 ID；模型没有授权、改范围、写库或突破预算的能力。
- `guided` 是可分支的任务策略，不是另起一个通用规划器。先写两个具体策略；等第三种任务出现重复逻辑再抽象。

### 路由表

| 信号与前提 | 路径 | 不应发生 |
|---|---|---|
| `EXPLAIN_SELECTION`，有选区，问题仅涉及眼前句意 | DIRECT：选区及允许的局部上下文，直接生成一次 | 先跑规划、查全书、自动召回跨会话记忆 |
| `WHO_IS_THIS`，短且明确的名字，书籍已锁定 | GUIDED：精确查找、检查候选、必要时补查 | 把代词“他”、长段落直接当实体；把首次出现等同于身份 |
| `LIBRARY`，明确要求对比两本指定书 | GUIDED：解析书名、并行查两书、按缺口补查 | 将任意两本命中书当作指定书；用个人笔记替代原文 |
| `LIBRARY`，纯统计，如“我今天读了几分钟” | 后续 DIRECT：用时区和统计服务直接渲染数字 | 将“今天读多久合适”误判为查数字；为一次查数生成计划提案 |
| `TRACE_EARLIER`、出题、复盘、计划变更、普通自由提问等 | 首版 LEGACY：当前受控 Tool Calling | 因为某个 hint 自动取得写权限或联网权限 |

`intentHint` 不是授权。选区来自 [HighlightPopover](../../frontend/src/features/reader/components/HighlightPopover.vue)，自定义问题也可能带选区；书架的 `IDEA_SYNTHESIS` 只是回答倾向，不等于指定两本书。首次仅对明确书名（如两个《书名》）做本人书架匹配。重名或无法唯一定位时列出可选版本；跨书请求来自锁书入口时提示切换范围，绝不自动升级。

## 4. 两条可实现的决策路径

### 4.1 人物回查

1. 从选区取原词，保留原文；仅归一化空白、标点和明确的书写变体。选中代词时优先从允许的邻文消歧，仍不明确则问“你指的是哪一位？”。选区只提供指向，不自行分配书证标签。
2. 复用 [findFirstMentions](../../backend/src/main/java/com/readingagent/modules/rag/service/RagRetrievalService.java) 的最早和最近匹配，各取至多两条。排除目录、前言等非正文；现有登记路径的 sectionRole 可能为空，需要从索引元数据补齐。只查“上次”时严格排除当前位置及其后片段，不能定位时不声称是上次。
3. 先检查是否确有姓名、是否只命中选区自身、是否有说明人物关系的上下文。对简单情况直接以命中材料生成一次；提示词要求把原文事实和推断分开。单纯同名只能证明提及，不能自动认定同一人。
4. 无有效前文时，在同一本书和同一上界内做一次混合检索，使用邻文里的称谓、别名或相关事件；没有新关键词则不重复调用。有歧义时展示两个候选请读者确认。索引未就绪返回可重试状态，不说“书里没有”。
5. 目标：正常路径 0 次模型规划、1 次回答；空结果可直接渲染提示。不要把 Embedding、标题、摘要等额外调用记作免费。

### 4.2 指定两书对比

将任务分为 `A.PASSAGE(topic)` 和 `B.PASSAGE(topic)`。用户要求结合笔记时增加 `PERSONAL(topic, A|B)`；要求“分别结合两本书的笔记”则拆成两项。笔记存在但与主题无关也算缺失。一个材料可以支撑多个论点，但不能跨书或跨来源冒充。

| 观察 | 下一步 | 停止条件 |
|---|---|---|
| 书架命中两个唯一的本人 bookId | 按 bookId 并行查两书；显式要笔记才查对应书的个人记录 | 查询范围由服务端锁定 |
| 甲 5 条、乙 0 条、笔记 2 条 | 只针对乙改写一次关键词，或换检索方式 | 同一调用指纹不得重复，禁止再做无目标全库搜索 |
| 乙也有命中，但仅是目录或与主题无关 | 拒绝弱证据；若有预算且还未补查则定向查乙 | 两边都要有能支持主题的实际引文 |
| 双方原文均有，笔记未找到 | 输出原文比较，明确缺个人笔记 | 要求笔记时标为 PARTIAL；不能代写用户观点 |
| 乙仍无材料或乙工具超时 | 只给甲的材料，分别说明“未找到”或“查询暂不可用” | PARTIAL，不生成两书异同比较 |
| 证据相互冲突 | 并列展示出处和解释差异；版本不明时澄清 | 不凭相似度选出所谓正确观点 |
| 无有效材料 | 说明范围和不足，可请用户指定章节 | ABSTAIN，不调用模型补故事 |

复杂比较可用一次结构化模型判断，同时完成相关性筛选和缺口改写，避免另加 Planner、Critic、Rewriter 三次请求。输入是任务项和带标签的候选原文窗口，不是卡片开头随意截取的几十个字。输出示例：

```json
{
  "support": [
    {"need": "A.text", "label": "C1", "quote": "他在走之前又回头望了一眼。"}
  ],
  "missing": ["B.text"],
  "suggestedQuery": {"need": "B.text", "query": "送别 告别 车站"}
}
```

这是虚构样例。服务端验证 need、书 ID、材料类型、原文子串和范围；缺项以验证后重新计算的列表为准，不信任模型自报的 `missing`。只有程序可以把建议变成工具调用。补查后只复核新增材料；无效 JSON、未知标签、超时按未证实处理，不无限修复。精确引文匹配只能证明文字存在，不能证明推论成立，仍需人工标注评测。

### 4.3 一轮如何结束

```text
resolveScope -> startOrReplay -> route -> loadAllowedContext
  -> chooseInitialActions
  -> [reserve -> execute -> merge -> assess -> targetedRetry?]
  -> assemble(required evidence first) -> recheckCoverage
  -> streamAnswer | renderPartial | clarify | abstain
  -> persist -> optionalBackgroundJobs
```

每次补查必须有缺口、新调用指纹和可用预算。没有新增可用证据、同一缺口补查过一次或预算不足即停止。若只因装配裁剪丢失证据，先重新分配上下文，不再检索。已取消则直接结束，不进入生成和后台任务。兼容路径在路由后走原循环，不叠加一遍新规划。

### 4.4 怎样接住澄清后的下一句

不要让用户选完“第二个”之后从头提问。仅在出现歧义时，把待澄清的任务类型、原问题 ID、缺项、按显示顺序排列的候选引用和作用域指纹，随该轮消息存成可空的结构化元数据。不要存工具上下文、模型推理文本或整份证据。沿用现有会话和普通文本回复，无需新 SSE 事件。

下一轮只检查同用户、同会话最近完成的待澄清轮。能明确对应候选时，重新验证所有权、版本及当前阅读范围，重新取证再继续；不沿用旧权限或旧预算。换书、改变范围、过期或新问题均结束旧澄清。测试“第二个版本”、候选书被删除和“算了，换个问题”。若首版暂不存这段状态，澄清文案要请求用户重新提供完整书名和问题，不展示无法兑现的编号选择。

## 5. 所有路径共用的边界

**防剧透。** 工具查询前限制范围，工具结果进入决策模型前再过滤，最终装配再校验。不要等 SSE 输出后才补救。

- [ReadingPositionResolver](../../backend/src/main/java/com/readingagent/modules/retrieval/service/ReadingPositionResolver.java) 在部分定位失败场景返回 null 或章末，而检索的 null 表示不限。显式区分 `UNBOUNDED`、`VERIFIED_PREFIX`、`UNKNOWN`。防剧透且位置不明时只用已确认前章及本次选句，无可确认前章就只用选句。当前命中 chunk 可能含本页之后的文字，无法精确裁剪时排除该块。客户端上界只能收紧已核实范围。
- 当前章未读完，不使用整章摘要；按已完成章节取缓存摘要。无法定位到已读片段的同章笔记、札记和图谱事实不进入防剧透回答。锁书范围始终校验 bookId，与是否开启防剧透无关。
- [AgentConversationStore.history](../../backend/src/main/java/com/readingagent/modules/readingagent/service/AgentConversationStore.java) 需按 requestId 配对问答。短期对防剧透请求排除无法证明范围的旧问答；后续持久化书籍版本和证据上界，仅复用当前允许范围内的完整轮次。回翻、全书切回已读、重新索引均需重验。无来源的跨会话摘要不得补回。
- 兼容路径的零工具直答只能用于无需书证的场景。明确的书内事实题若无证据，不直接透传决策模型的自由文本。书外知识即使启用，也不充当书内情节证据。

**可引用集合。** 当前流式与完结校验取 `registry.allEvidence()`，这大于实际送入最终模型的集合。改为冻结通过范围校验的 `PromptEnvelope.hydratedEvidence()`，保留实际装配的截断内容，供 `drainCompleteText`、`flushPending`、`apply` 和保存引用共用。装配时保护支持引文所在的窗口，装配后再次验证支持句仍在。无模型的模板答案也要显式提供实际展示的材料集合。对比较任务，先验证支持项再开始流式输出；禁止把已经发出的文本当作可撤回。若需要严格控制结论和出处，先生成结构化对比要点再由服务端渲染，普通问答仍走流式。

**动作。** 新增两个只读策略均不绑定提案工具。通用路径保留现有提案及独立确认接口；无用户明确动作意图时禁止建提案。已有计划提案工具可能落库，不能视为无副作用的只读 Tool，不并行重试，不做线上双跑。未支持的约束应明确告知，不自动换成近似计划。

**幂等与取消。** 新请求与重复命中 PENDING 必须可区分；只有成功抢占本次执行权的请求启动引擎，同 ID 已完成则按同一用户及请求指纹回放，参数冲突拒绝。考虑首轮重试时客户端补传服务端刚分配的 sessionId。工具与模型调用前检查断连、剩余时间；为下游设置实际超时并取消未完成任务，不能只给 SSE 设置超时。旧循环截断过多工具时，每个 tool_call_id 都要有匹配响应，或直接停止决策，不能发送残缺消息历史。

## 6. 预算与未来 AI Gateway 的边界

以下为首轮实验上限，非实测性能。工具数按实际下游查询计，模型数为前台 Chat 请求，含最终生成，单独记录 Embedding 和异步任务。

| 路径 | 前台 Chat 上限 | 只读查询上限 | 预算耗尽 |
|---|---:|---:|---|
| 纯选句解释 | 1 | 0 | 仅展示选句或提示重试 |
| 人物回查 | 2 | 2 | 展示找到的材料或澄清 |
| 两书比较 | 3 | 6 | 输出已核实的部分，列出缺口 |
| 兼容循环 | 3 次决策 + 1 次回答 | 6 | 保留已有证据，不再请求决策 |

预算在并行派发前按稳定顺序预留，保留最终生成所需额度。指纹至少含工具名、已验证书 ID、范围上界、归一化查询、模式和过滤条件。兼容路径工具预算用完后在下一次 `model.call` 之前退出；有工具时决策轮只需选择工具或停止，避免生成一篇随后被丢掉的答案。

Agent 决定“要做什么、还值得继续吗”；网关决定“用什么模型、费用多少、是否可调用”。先在现有 `UserScopedChatModel` 旁记录 `runId / taskKind / phase / provider / model / usage / latency`，phase 区分 DECISION、ASSESS、ANSWER、DIGEST、TITLE、MEMORY。异步费用关联原 run；没有 usage 就标为未知或估算，不填零。用户自带 Key 不跨供应商静默降级。第一版不缓存个性化最终答案。

## 7. 交付与验收

按以下顺序提交，每步可独立评审。功能开关默认关闭，按任务启用；回退只切换策略，不撤掉范围、引用和幂等修复。

| 顺序 | 交付内容 | 最小验证 |
|---|---|---|
| PR 1 | 固定当前行为及失败用例，建立 `eval/agent` 基线；冻结模型、语料与配置 | 记录实际模型次数、工具次数、首字延迟、任务结果；不把旧检索 Hit@5 当 Agent 成功率 |
| PR 2 | 收紧历史、章节摘要、定位失败及引用集合；区分 PENDING 重入 | 全书切回已读、章中回翻、未装配标签、并发重复请求、SSE 拆分标签测试 |
| PR 3 | 抽出共享调用执行和预算保护，接入 `TaskRouter`；先开选句解释和人物回查 | 对照旧路径，精确命中不规划，漏查只补一次，失败不编造，取消后不再调用 |
| PR 4 | 两书匹配、并行取证、证据缺口、结构化评估与部分回答 | 缺乙只补乙，甲笔记不能代替乙原文；裁剪后缺证据不得输出完整比较 |
| PR 5 | 用同一任务集回归、按任务放量，再决定是否引入模型分级 | 输出质量、延迟、每成功任务成本对照表，失败样例可重放 |

### 首批测试数据与观察项

先用仓库 [demo EPUB](../../infra/demo/books/) 和可控测试片段构造 30 题：选句 4、人物 8、两书比较 8、范围切换 6、兼容与动作 4。另设并发、断连、超时和流式拆分等基础设施测试。每题记录问题、scope、历史、期望来源与禁用材料、允许的终态、调用上限。用稳定书籍别名和原句定位，不硬编码每次导入变化的数据库 ID。现有 [检索集](../../eval/README.md) 中的“哪本书里……”是找书任务，不能直接当指定两书比较。

- **CI**：脚本模型 + 真实策略，断言工具参数、顺序约束、上限、可见上下文、回放与终态。扩展已有 `ReadingAgentEngineTest`、`SpoilerBoundaryTest`、`EvidenceRegistryAndAssemblerTest`、`ReadingAgentStreamIntegrationTest`。另用可控延迟验证并行顺序不影响证据覆盖。
- **离线真模型**：固定模型及提示词版本，旧路径和新路径各跑同一批题，人工核对支持关系和是否恰当拒答。把“正确部分回答”和“完整解决”分别报告。样本小先报分子/分母，不承诺提升幅度。
- **上线门槛**：固定边界用例零越界、零未确认写入、零未装配引用；目标任务不得因降本损失已通过的关键案例；对比前台请求数、实际费用、首个可读 token 延迟。每成功任务成本 = 同批全部请求费用（含失败及关联后台任务）/ 达到预设成功条件的题数；分母为零时不计算。
- **可解释记录**：记录 task、route、缺口、补查原因、停止原因、预算消耗和真实调用耗时。前端只展示“已找到甲的原文，正在补查乙”等用户能验证的进度；不记录模型私有推理、密钥和整段私人笔记。技术完成状态与任务结果分开，HTTP 成功并不等于任务完成。

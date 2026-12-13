# 读者视角的伴读体验审计

> **状态说明（2026-12-13）**：本文保留当天下午的审计快照。后续 #65–#86 已把当初的 `expected fail` 从 14 降到 **0**，包括快捷词静默改范围、Trace 留存、计划解析拦截、单本已读范围、依据标签与联网搜索标注；原始结论、复现步骤和当时的失败计数未改写，便于对照。
>
> 审计方式：把项目当成一个真实产品来用，而不是只看单测。  
> 环境：本机 `docker compose` 完整栈（前端 `:5173`、后端 `:8080`、Postgres、SeaweedFS、RabbitMQ），真实 DeepSeek 对话模型，真实 EPUB（《局外人》，173 个 chunk，阅读进度 50%，第 11 章），真实划线/批注/札记/阅读会话。  
> 手段：浏览器实际操作（Playwright 驱动）、`POST /api/agent/stream` 的真实 SSE、`POST /api/plans/proposals` 的真实请求，以及新增的读者旅程测试。

## 一、先给结论

1. **“生成计划”现在确实不能用，而且不是偶发失败。** 真实请求稳定返回 `409 Plan draft contains an invalid item`；页面把英文原文直接展示给读者。根因在“章节按当前进度旋转后，又被当成线性顺序拼接”，某一天的计划项会从第 18 章跨回第 9 章，`startSpine > endSpine`，被校验器拒绝。后端新增测试已稳定复现。
2. **“整本书仍然防剧透”没有在“确实选中整本书”时复现**：真实请求是 `WHOLE_BOOK / spoilerGuard=false`，回答也能讲全书。读者之所以觉得“还是防剧透”，最可能是三个交互原因：抽屉一关一开，范围重置回“已读防剧透”；回答流式输出时范围按钮被禁用，点击被静默吞掉；快捷提示词会把范围悄悄改回“已读防剧透”。这三条都能稳定复现。
3. **比“防剧透开关误开”更严重的是“防剧透开了也没防住”。** 在“划词问这人是谁”的防剧透回合里，回答引用了书前那篇**全书评论/导言**，引文卡片直接写出“默尔索……承认自己犯了杀人的命案”“司法机器……”，等于把后半部关键剧情放在读者眼前的“依据”里。在全局书架模式问“这本书的历史背景”，助手又把读者**后面章节的批注**（“我又朝那具尸体开了四枪”）拿来识别书名，并指出“正处在海滩事件走向审判的过渡段”。
4. **背景知识问题被当成“查笔记/查图谱”处理。** 真实一轮 3 个决策回合、6 次工具调用（`search_passages`、`get_reading_state`、`explore_knowledge_graph`、`search_notes_and_reflections`），最后回答 400 多字的作者生平/历史背景，**没有任何引用**，并自述“这是公共常识，不是你书内资料的摘录”。这不是读者要的“这本书的历史背景”，也绕过了“资料不足就坦白”的承诺。
5. **Trace 既啰嗦又留不下来。** 读者看到的是 `检索与工具协同 · 第 2 轮调用：explore_knowledge_graph（累计证据 3 条）` 这种内部工具名 + 全量摘要；两轮检索显示成两个一模一样的“检索与工具协同”小标签；回答结束后轨迹直接消失（真实 UI 验证 `TRACE_AFTER=[]`）。全局助手页的标签只剩节点名，工具名和轮次藏在 `title` 悬浮提示里，触屏和键盘用户看不到。

## 二、新增的读者旅程测试

这些测试不是“证明现有实现正确”，而是把“读者会怎么用、什么算不合理”写成可执行契约。

| 文件 | 数量 | 结果 | 作用 |
| --- | --- | --- | --- |
| `frontend/src/features/agent/readerExperience.audit.spec.ts` | 10 | 2 通过 + 8 预期失败 | 书目模式：范围持久化、流式期间换范围、轨迹留存、工具名泄露、证据数口径、快捷词改范围、背景入口 |
| `frontend/src/features/assistant/assistantReaderAudit.spec.ts` | 4 | 1 通过 + 3 预期失败 | 全局助手：单书/范围收窄、可展开轨迹、未读材料提示 |
| `frontend/src/features/plan/planGeneration.audit.spec.ts` | 4 | 1 通过 + 3 预期失败 | 计划失败文案、候选书解析状态、失败时点名具体书 |
| `backend/src/test/java/com/readingagent/modules/readingagent/ReaderExperienceAuditTest.java` | 4 | 4 通过（其中 3 个刻画缺陷/根因） | 整本书范围语义、旋转章节序导致倒序计划项、真实 409 根因、线性序对照 |

运行结果：

```text
frontend: Test Files 50 passed; Tests 195 passed | 14 expected fail
backend:  ReaderExperienceAuditTest — Tests run: 4, Failures: 0, Errors: 0
```

`it.fails(...)` 的约定：**现在失败 = 缺陷仍在**；将来修好后这些测试会变成“意外通过”，提醒把它提升为普通 `it(...)`。

复跑：

```powershell
cd frontend; npm test
cd backend; .\mvnw.cmd -o -Dtest=ReaderExperienceAuditTest test
```

## 三、逐条发现

### F1（P0）“生成计划”稳定失败，读者看到英文报错

**读者看到**

- 在“阅读进程 → 阅读计划 → 还没有进行中的阅读计划 → 生成计划”，填 7 天 / 20 分钟 / 在读书目，点“生成计划提案”；
- 真实页面提示：`Plan draft contains an invalid item`（英文，且没有“重试/去解析/换书目”等下一步）；
- 候选书目只写“在读书目 / alibi / 自动纳入”，完全看不出这本书是否已解析、是否可规划。

**真实证据**

```http
POST /api/plans/proposals  →  409
{"code":409,"message":"Plan draft contains an invalid item","data":null}
```

真实浏览器读到的提示（Playwright 提取）：

```text
ALERTS=["Plan draft contains an invalid item"]
FORM_TEXT="... 在读书目 alibi 自动纳入 ... Plan draft contains an invalid item ..."
```

**根因（已用后端测试钉死）**

1. `PlanToolMapper.chapterOutlines` 为了让计划“从当前进度开始”，把章节排成  
   `[当前章…书末] + [书首…当前章之前]`，即 `11,12,14,15,16,17,18,10,9,8,7,5,4,3,2,1`。
2. `DeterministicPlanAllocator` 把这段旋转后的列表当**线性阅读顺序**拼接。某一天的 20 分钟会先读第 18 章，再继续读第 10、9 章，`Segment.extend` 只更新终点，于是产出一个  
   `startSpineIndex=18, endSpineIndex=9` 的计划项。
3. `PlanDraftValidator.validateItem` 要求 `endSpineIndex >= startSpineIndex`，直接抛  
   `409 Plan draft contains an invalid item`。
4. 就算不跨天合并，这个顺序也会把“书首章节”排在“书末章节”之后，计划本身在语义上就是倒着读。

对应测试：

- `ReaderExperienceAuditTest.allocatorProducesAReversedSpineRangeWhenTheChapterListWrapsAtProgress`
- `ReaderExperienceAuditTest.planDraftValidatorRejectsThatDraftAsTheLiveEndpointDoes`
- `ReaderExperienceAuditTest.linearChapterOrderProducesMonotonicItems`（对照：线性顺序不会产生倒序项）
- `planGeneration.audit.spec.ts` 的三个预期失败：英文原文、无解析状态、失败不点名具体书

**相关位置**

- `backend/.../plan/persistence/PlanToolMapper.java` `chapterOutlines`
- `backend/.../plan/service/DeterministicPlanAllocator.java` `BookCursor.planningChapters` / `take`
- `backend/.../plan/service/PlanDraftValidator.java` `validateItem`
- `frontend/src/features/plan/planView.ts` `planErrorMessage`（没有映射 `plan draft contains an invalid item`）

**建议**

- 章节列表按**真实阅读顺序**返回；计划从当前章开始，但只向后追加，不旋转、不回头。
- 若某天装不下整章，宁可留白/顺延，也不要让一个计划项跨过“旋转接缝”。
- 后端失败返回可操作的中文错误，并带上具体书与原因；前端表单展示每本书的 `parseStatus`，未解析的书禁用并给“等待解析/重新解析”入口。
- 前端候选列表当前拉 100 本，后端只看前 10 本（`plan.agent.book-limit`），也应统一，否则选到第 11 本会得到“所选书籍不能用于本次计划”。

---

### F2（P0）防剧透模式会通过“书前导言/评论”泄露后半部剧情

**读者看到**

在第 5 章（进度 50%）选中“默尔索”，点“这是谁？”，问题明确写着“请仅依据我已读到的前文回答，不要剧透后续情节”。回答正文说“涉及后文的情节，我不便多说”，但下方的“回答依据”卡片写着：

> “主人公默尔索非常干脆地承认自己犯了杀人的命案，面对着人群社会与司法机制……”
> “《局外人》着力表现的正是法律机器运转中对人性、对精神道德的残杀……”

这等于直接告诉读者：后面会杀人、会受审，而且是以司法迫害为主题。

**真实证据**

真实 SELECTION 回合（`spoilerGuard=true`）：

```text
steps:
- 解析阅读进度与记忆 | 作用域 SELECTION（防剧透）
- 检索与工具协同 | 第 3 轮调用：search_passages、read_chapter（累计证据 21 条）
- 装配分层上下文 | 装配 SELECTION 上下文（证据 5 条，约 2327 tokens）
citations:
- [C1] PASSAGE chapter=《局外人》的社会现实内涵与人性内涵 spine=5
  "...主人公默尔索非常干脆地承认自己犯了杀人的命案..."
- [C8] PASSAGE chapter=... spine=5
  "...法律机器运转中对人性、对精神道德的残杀..."
```

**根因**

- 这篇“社会现实内涵与人性内涵”是全书评论，位于 `spine=5`、`chunk 4–31`，在文件物理顺序上位于进度（`maxChunkIndex≈83`）之前。
- 解析器把它的 `section_role` 标成了 `BODY`，而不是 `FRONT_MATTER`。SQL 的防剧透过滤是  
  `section_role = 'BODY' OR 当前边界所在章`，于是它被当成正文放行。
- 更一般地：`ReaderKnowledgeTools.queryBookScopedNotesAndReflections` 只按 `book_id` 过滤，**完全不按当前阅读位置过滤笔记/札记**；`ConceptGraphTool`、`LibraryPassageRetrievalService.search` 也没有逐书边界。只要模型选择这些通道，后面章节的笔记、札记、图谱关系同样会进入受限回合。
- 引用卡片是读者可见的，即使正文克制，引文本身也会泄露。目前 `CitationFilter` 只过滤“标签是否合法”，不检查引文是否越界。

**建议**

- 导言/序/评论/附录必须识别为 `FRONT_MATTER` / `BACK_MATTER`，并在防剧透回合中**整体排除**，不能因为“物理位置在进度之前”就放行。
- 笔记、札记、图谱关系、跨会话记忆、对话摘要都要带“首次可见位置/章节”并在入模前按边界过滤；无法判断时宁可不用。
- 引用卡片也要做同样的边界过滤；不能出现“正文没剧透，依据卡片剧透”。
- 增加端到端验收：进度 50%、导言含结局分析、后半章有批注，问“这人是谁”，断言入模材料、回答、引用卡片都不含越界信息。

---

### F3（P0）“整本书”选择会在关抽屉/流式输出/快捷词时被悄悄改回防剧透

先澄清：**真正选中“整本书”时，请求和回答都没有防剧透**。真实 UI 请求是：

```json
{"level":"WHOLE_BOOK","spoilerGuard":false,"bookId":45,"spineIndex":11}
```

回答也完整讲了杀人、受审、死刑。所以“整本书仍开防剧透”不是后端的范围判断问题，而是**读者以为自己还在整本书，实际已经不是**。

**可复现的三条路径**

1. **关掉抽屉再打开，范围重置。** `AiCompanionDrawer` 在 `ReaderPage` 里是 `v-if="companionOpen && location"`，关闭即卸载 `BookChatPanel`，`selectedScope` 回到初始值 `READ_SO_FAR`。真实浏览器验证：

   ```text
   OPEN1_WHOLE_CHECKED=true    OPEN1_BADGE=0
   REOPEN_WHOLE_CHECKED=false  REOPEN_GUARD_CHECKED=true  REOPEN_BADGE=1
   ```

   读者选过“整本书”，去读两页再打开问“这人是谁”，实际发出去的是“已读防剧透”。

2. **回答流式输出时，范围按钮是 disabled。** 读者看到答案在生成，顺手点“整本书”，点击被浏览器丢弃；按钮只有 `opacity-50`，没有“已切换/稍后生效”的反馈。测试 `lets the reader change scope while an answer is streaming instead of silently ignoring it` 预期失败。

3. **快捷提示词会静默改范围。** `triggerQuickPrompt` 先 `selectedScope.value = chip.recommendedScope`，四个快捷词全部是 `READ_SO_FAR`；读者刚从“整本书”切过去，点“接上戏/梳理已出场人物”，范围就被改回防剧透。测试 `does not silently switch the visible 整本书 scope back to READ_SO_FAR when a quick prompt is tapped` 预期失败。

另外，抽屉标题是“伴读助手 · 本书模式”，默认却是“已读防剧透”，首屏提示“默认仅检索你已读进度，避免剧透后续内容”。对读者来说，“本书模式”很容易被理解成“整本书”，而实际默认是“当前进度之前”。这也是误解来源之一。

**建议**

- 范围按书 + 会话持久化（localStorage 或会话记录），至少同一次阅读会话内关闭/重开不丢。
- 流式输出期间允许切换范围：要么排队到下一次提问，要么在 UI 明确显示“本轮仍用已读范围，下一轮切到整本书”。
- 快捷词不要静默改用户已选范围；如果快捷词语义必须防剧透，就在按钮上显式写“已读防剧透 · 接上戏”。
- 抽屉标题或副标题明确显示当前范围，例如“本书模式 · 整本书（可能包含未读内容）”。

相关测试：

- `readerExperience.audit.spec.ts` 的 `keeps the reader's 整本书 choice when the companion drawer is closed and reopened`
- `lets the reader change scope while an answer is streaming instead of silently ignoring it`
- `does not silently switch the visible 整本书 scope back to READ_SO_FAR when a quick prompt is tapped`

---

### F4（P1）Trace 不是“简洁但看得到轨迹”，而是“啰嗦、内部名、且留不下来”

**真实一轮（全局助手，背景问题）**

```text
检索与工具协同 · 第 1 轮调用：search_passages、get_reading_state、explore_knowledge_graph（累计证据 8 条）
检索与工具协同 · 第 2 轮调用：search_passages（累计证据 14 条）
检索与工具协同 · 第 3 轮调用：search_notes_and_reflections（累计证据 17 条）
装配 LIBRARY 上下文（证据 3 条，约 154 tokens）
```

**问题**

- **内部名直接给读者看**：`explore_knowledge_graph`、`search_notes_and_reflections`、`get_reading_state` 是代码里的 snake_case，不是读者语言。
- **重复标签**：两轮检索都是“检索与工具协同”，标签完全一样；轮次和工具名只在会被下一帧覆盖的状态行里出现，或者在 `title` 悬浮提示里。
- **留不下来**：书目模式回答完成后 `streamSteps.value = []`，轨迹消失（真实 UI `TRACE_AFTER=[]`）；全局页虽然保留 `<li>`，但只渲染 `step.label`，工具名/轮次/证据数都看不到，触屏和键盘也无法 hover。
- **口径不一致**：`context` 事件里 `evidence=17, hydratedEvidence=3`，但界面写“已定位 17 条依据”；实际进入最终模型的只有 3 条。读者会以为有 17 条依据支撑。
- **标签语义不准**：每一步都叫“解析阅读进度与记忆”，连 `WHOLE_BOOK` 也是；这一步实际做的是范围解析 + 记忆/画像加载，读者看到的和发生的事不对应。
- **失败不可见**：工具抛错会被引擎吞成 `Tool execution failed cleanly` 字符串喂回模型，UI 没有任何一步“某个工具失败/降级”的提示；读者只看到一段自信的回答。
- **trace 表也没存工具名/查询词**：`agent_run_steps` 只有 `node_name/summary/duration`，`agent_runs` 只有计数。事后无法回答“这轮到底查了什么、命中哪几条”。

**建议**

- 面向读者的步骤文案用短、稳的领域词：`查找原文`、`查你的划线`、`查知识图谱`、`看阅读进度`；轮次放在 chip 内，如“查原文 · 1”“查原文 · 2（补充）”。
- 完成后保留可展开的“本轮依据”：默认一行“用了 3 条资料（2 段原文、1 条划线）”，点开看工具、查询词、命中数、耗时。
- 状态行只显示“正在查…”的短句，不要展示内部工具名和累计证据数；证据数统一用 `hydratedEvidence`，并区分“检索到/实际使用”。
- trace 持久化工具名、参数摘要、每工具命中数、是否降级；失败必须是显式步骤，而不是隐藏字符串。
- 顺带修 `finishTrace`：现在把 `decisionRounds - 1` 写进 `reflection_rounds`，语义是错的。

相关测试：

- `readerExperience.audit.spec.ts` 的 `keeps a durable, reviewable trace after the answer finishes`、`distinguishes repeated retrieval rounds...`、`does not expose internal snake_case tool ids...`、`reports the evidence that actually reached the model...`
- `assistantReaderAudit.spec.ts` 的 `keeps an expandable trace of what the agent did after answering`

---

### F5（P1）“这本书的历史背景是什么”被当成笔记/图谱检索，最后靠模型常识硬答

**真实回合（LIBRARY，问题：这本书的历史背景和作者背景是什么？）**

- 工具：`search_passages` + `get_reading_state` + `explore_knowledge_graph` → 再查 `search_passages` → 再查 `search_notes_and_reflections`，共 6 次、3 轮、约 3 秒（这是工具耗时，不含 LLM）。
- 回答开头：

  > “你在书架里的这本书记录名为《alibi》……但你的书架资料里只有 2 条划线批注和 1 篇读后札记，没有作者生平或历史背景条目，所以下面的背景是公共常识，不是你书内资料的摘录；我不标注 [N]/[R] 标签。”

- 然后给出 400 多字的作者生平、1940 年法国/阿尔及利亚历史，**零引用**。

**问题**

- 工具集里根本没有“书籍元数据/作者/出版信息/导言”工具。`ScopeAwareToolBinder` 的 `WHOLE_BOOK` / `LIBRARY` 白名单只有原文、笔记、图谱、进度、提案；`books.author` 字段存在，但没有任何工具暴露给模型。
- 决策提示词只说“需要事实依据、原文核对、防剧透首现定位、章节骨架、个人笔记、图谱或提案卡片时调用工具”，没有“背景知识/作者/历史语境”的路径。
- 外部知识是 opt-in，而且 MCP 未启用时按钮**整个不渲染**（`enabledMcpServers.length > 0` 才显示）。读者想“联网查背景”都找不到入口。
- 因为 `ReadingAgentEngine` 有“0 工具 + 直接回答”的快速路径，模型完全可以用预训练知识作答，不进入带引用约束的最终 prompt。这个回合虽然不是 0 工具，但最终回答同样没有引用，说明“无依据也可以答”没有硬约束。
- 对“背景”这种问题，查读者笔记/图谱本身就是错配：新读者没有笔记，也照样应该能问“这本书写于什么年代、作者是谁、为什么重要”。

**建议**

- 增加只读书目元数据工具：标题、作者、出版信息、目录、导言/后记、章节角色；能引用就引用。
- 把“背景/作者/历史语境”作为显式意图路由：优先书目元数据/导言，其次外部知识（若启用），最后才允许“公共常识”，且必须标注“非书内资料”。
- 让外部知识入口始终可见：未配置时显示“未启用（去设置）”，而不是消失。
- 对 `WHOLE_BOOK` / `LIBRARY` 的背景问题，不应强制先查个人笔记/图谱；可以并行，但不能把“查不到笔记”当回答依据。

相关测试：

- `readerExperience.audit.spec.ts` 的 `offers a discoverable background-knowledge path even when no external MCP server is enabled`
- `assistantReaderAudit.spec.ts` 的 `warns that a library-wide answer can include passages beyond the reader's current progress`

---

### F6（P1）全局书架模式没有“这本书”的边界，且会把未来笔记拿来当线索

**真实回合（LIBRARY，背景问题）** 第一段就用读者**第 18 章（结尾）**的札记来识别书名：

> “从划线内容（‘今天，妈妈死了……’‘我又朝那具尸体开了四枪’）看，它对应的是加缪《局外人》。”

读者进度是第 11 章（50%）。这条“我又朝那具尸体开了四枪”来自第 16 章（三）的批注，属于未来剧情。

**根因**

- `LIBRARY` 范围没有 `bookId`，`search_passages` 走 `LibraryPassageRetrievalService.search`，SQL 只按 `user_id` 过滤，没有逐书 `maxChunkIndex`；笔记/札记/图谱同样没有逐书边界。
- 全局助手页面（`AssistantPage.vue`）固定 `scope: { level: 'LIBRARY', spoilerGuard: false }`，没有范围/书目选择；读者无法说“只查《局外人》，只到第 11 章”。
- 设计文档里“全库入口若使用多本未读完的书，应按书给定边界或明确告知使用未读内容”没有落地；UI 也没有任何“可能包含未读内容”的提示。

**建议**

- 全库检索按书解析“该书当前进度”，对每本书分别加上界；做不到就明确告知“本次会使用未读内容”，并让读者确认。
- 全库助手至少支持选中一本书/一个范围；跨书比较也要能指定两本书，而不是让模型自己猜书名。
- 笔记/札记/图谱/记忆同样按逐书边界过滤；读者的“未来批注”不应在受限回合被当作身份线索。

---

### F7（P2）“已读防剧透”其实是“当前页及之前”，不是“历史最远已读”

`ReadingPositionResolver.resolveSpineIndex` 优先使用本次请求的 `spineIndex`（当前视口），只有没传时才回退到保存的进度。于是读者回翻第 1 章再问“这人是谁”，范围只到第 1 章末尾，助手会忘掉第 3–5 章已经读过的内容；而界面标签写的是“已读防剧透 / 仅依据你已读到的进度”。

这是一个产品语义选择，但当前标签会让读者误解。建议：

- 要么改成“截至当前页防剧透”，并在 UI 说明；
- 要么“已读范围”按**历史最远进度**计算，另外提供“只看这一页”的显式选项；
- 回跳旧章时至少提示“本轮只用到第 1 章，是否改用已读到的最远位置？”。

---

### F8（P2）计划候选书与解析状态的信息断层

- `BookVO` 没有 `parseStatus`，前端候选列表无法显示“解析中/失败/未解析”；`InitialPlanForm` 只按 `status !== 'FINISHED'` 过滤。
- 后端只取前 `bookLimit=10` 本（按 READING/UNREAD/其他 + updated_at），前端 `listBooks` 拉 100 本；选到第 11 本会得到“所选书籍不能用于本次计划”，但读者不知道为什么。
- `FINISHED` 书不能重读规划，也没有提示“已读完的书不参与计划”。
- 后端 409 的若干英文消息（`Plan draft contains an invalid item`、`Plan ranking failed`、`No parsed chapter content...`）没有全部被 `planErrorMessage` 映射，读者会看到英文。
- “生成计划提案”失败后，错误只出现在表单底部一行，不滚动、不聚焦；读者可能以为按钮没反应。

**建议**：给候选书带 `parseStatus`；未 READY 禁用并解释；统一前后端书目上限；补全错误映射；失败时把错误放在按钮附近并聚焦。

---

### F9（P2）回答可以“无引用”通过，引用标签只证明材料存在

- 最终回答的引用过滤只校验标签是否在 `EvidenceRegistry` 里；它不校验句子是否真的由该材料支持。
- 0 工具快速路径直接把决策轮的文本当最终答案流式输出，完全不经过带引用约束的最终 prompt。背景问题、常识问题都可能走这条路。
- `explore_knowledge_graph` 的 facts 可以不带引用进入 `<facts>`，模型生成的图谱摘要也可能被当成事实。
- 真实背景回答 400 多字、零引用，说明“资料不足时坦白说明”只是提示词愿望，不是硬约束。

**建议**：明确区分“有书内依据”“读者笔记”“模型常识/推断”三类；无依据就必须标注；对 0 工具路径也应用同样的引用/拒答策略；给“背景/常识”回答单独的产品文案。

---

### F10（P2）其他读者可感知的小问题

- 书目模式首屏“默认仅检索你已读进度，避免剧透后续内容”与“本书模式”标题冲突；建议标题直接写“本书模式 · 已读范围（防剧透）”。
- 回答流式输出时“停止生成”和范围按钮同时可用，但停止后范围点击仍可能丢失；需要统一的“本轮/下轮”状态。
- 全局助手欢迎语“今天想聊哪本书？”但实际只能全场检索，没有选书入口（`AssistantPage` 固定 LIBRARY）。
- 会话标题、历史会话按 `updatedAt` 分桶；如果服务端时间格式异常会全部落入“最近”，属于低优先级健壮性问题。
- `context` 事件把 `evidence` 与 `hydratedEvidence` 混用；建议事件字段直接给 `usedEvidence`，别让前端猜。
- `/api/agent/stream` 的 SSE 里 `event:` 与 `data:` 之间没有空格；这次能解析，但自写客户端容易踩坑（前端 `eventStream.ts` 用正则兼容了）。

## 四、我未能复现的部分（避免误报）

- **“整本书仍然开启防剧透”**：当 UI 真的选中“整本书”时，请求是 `WHOLE_BOOK / spoilerGuard=false`，`meta` 也是 `false`，回答完整讲到了结局；所以后端的范围判断没有把整本书误判成防剧透。可复现的是“读者以为在整本书、实际已回到已读防剧透”的三条交互路径（F3），以及“防剧透开着但被导言/笔记泄露”（F2）。
- **“生成计划”不是模型/Key 问题**：同一套 Key 下，对话、检索、笔记、计划排序都能跑；失败发生在排序之后的确定性校验，和模型输出无关。
- **“伴读助手每次都依赖笔记/图谱”**：不是每次都依赖；但在“背景/作者”这种问题上，工具集里只有笔记/图谱/原文，模型只能先查这些，然后靠常识补答（F5）。这是工具与意图路由的问题，不是模型随机行为。

## 五、建议的修复顺序

1. **P0 计划生成**：修 `chapterOutlines` 的旋转序 + `DeterministicPlanAllocator` 的拼接；加“计划项必须线性递增”的契约测试；把真实 409 变成可操作中文；候选书带解析状态。
2. **P0 防剧透有效性**：导言/序/评论/附录识别为 FRONT/BACK matter 并在受限回合排除；笔记/札记/图谱/记忆/引用卡片全部按逐书边界过滤；加“进度 50% + 导言含结局 + 后章批注”的端到端验收。
3. **P0 范围状态**：按书持久化范围；流式期间允许排队切换；快捷词显式标注/不静默改范围；关抽屉重开不重置。
4. **P1 Trace**：读者语言 + 轮次 + 可展开依据 + 完成后保留；状态行不再出现 snake_case；统一“检索到/实际使用”口径；trace 表存工具名与参数摘要。
5. **P1 背景知识**：加书目元数据/导言工具；背景意图显式路由；外部知识入口常驻可见；0 工具/常识回答必须标注。
6. **P2**：已读范围语义、全局助手选书、错误映射、计划候选上限、无障碍（触屏/键盘可展开轨迹）。

## 六、复现命令（本地）

```powershell
# 1) 起栈并 seed（seed 脚本需要 UTF-8 读取，PowerShell 5.1 下建议用 pwsh 或显式解码）
docker compose up -d --wait
.\infra\demo\seed-demo.ps1

# 2) 生成计划的真实失败
#   登录后 POST /api/plans/proposals，body:
#   {"requestId":"<uuid>","startDate":"2026-12-12","days":7,"dailyMinutes":20,"selectedBookIds":[45]}
#   → 409 {"message":"Plan draft contains an invalid item"}

# 3) 防剧透泄漏的真实回合
#    POST /api/agent/stream，scope:
#    {"level":"SELECTION","bookId":45,"spineIndex":11,"spoilerGuard":true,
#     "selection":{"quote":"默尔索","beforeContext":"今天，妈妈死了。","afterContext":"也许是在昨天，我搞不清。"}}
#    → 回答引用 spine=5 的导言，引文含“杀人的命案”“司法机器”

# 4) 范围重置的真实 UI（Playwright 脚本思路）
#    打开 /read/45 → 伴读助手 → 整本书（badge 消失）→ 关闭 → 再打开
#    → 已读防剧透被选中，badge 回来
```

---

**一句话总结**：这四个问题背后不是“模型不够聪明”，而是**范围/边界契约没有贯穿到数据层**（计划章节序、笔记/导言/引用、阅读位置），以及**读者可见状态与真实请求状态脱节**（范围重置、trace 消失、证据口径）。先把这些契约用测试钉住，再谈 Agent 的“设计感”。

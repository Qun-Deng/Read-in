# Read/In 的 Agent：从读者入口到执行边界

审查范围：当前工作区前端、后端、测试与已提交的检索评测。下表的“已有”是静态调用链所能证明的行为；“建议”是产品设计判断，不是既有承诺。本次没有运行模型、做用户访谈或重测质量。

## 一、能力清单：读者在哪遇到它

| 入口 / 代码位置 | 已有行为、读写对象 | 建议承担的职责，以及不应承担的职责 |
| --- | --- | --- |
| [书架级伴读页面](../../frontend/src/features/assistant/AssistantPage.vue) → [AssistantSkill](../../backend/src/main/java/com/readingagent/modules/assistant/agent/AssistantSkill.java) | 跨书查原文、划线/批注/札记、阅读概况、概念图谱；结合历史、画像和记忆作答，展示步骤、引用与可确认的重排提案。 | 用于读者确实想跨资料比较、追问或安排阅读的时候。事实精查、跨书综合、思辨追问、计划教练是任务或回答方式，不是四个独立 Agent，也不是资料范围。 |
| [阅读器“书籍对话”](../../frontend/src/features/chat/BookChatPanel.vue) → [单书上下文构建](../../backend/src/main/java/com/readingagent/modules/rag/context/RagContextBuilder.java) | 向当前书的索引提问，不是把整本书塞给模型。问题相关的片段加邻块进入上下文；结合短历史和可选画像生成回答，校验引用；引用跳章节。普通提交不传当前位置、选区或检索上界。 | 解释眼前的字句、人物和承接关系；默认能用前文但不偷看后文。保留明确选择的全书问答。不需要为一句释义启动全库规划。 |
| [同一抽屉的“本章回顾”](../../frontend/src/features/reader/components/ChapterReviewPanel.vue) → 同一个书聊端点 | 可以输入自己的问题/想法，但传的是 `reviewSpineIndex`。后端按该 spine 最多采六个片段，不按这个问题找证据；界面明示“含本章未读部分”。 | 适合章末回顾，保留为独立任务。问“这章第三次提到的甲是谁”要做**范围内按问题检索**，不是把回顾按钮改个名字。 |
| [选区与划线](../../frontend/src/features/reader/components/HighlightPopover.vue)、[笔记关联](../../frontend/src/features/graph/NoteLinks.vue) | 选区已有引文、CFI 范围和章节，可写笔记；已保存笔记可展示图谱关联。选中一次文本并不等于开启附带该选区的对话。 | 提供“问这段 / 这个人是谁”，不强迫读者先建笔记，也不把一次临时查问自动变成长期记忆或图谱节点。 |
| [互文图谱](../../frontend/src/features/graph/GraphView.vue) ↔ [ConceptGraphTool](../../backend/src/main/java/com/readingagent/modules/assistant/tool/ConceptGraphTool.java) | 图谱可从全架或本书浏览。助手按概念字符串查提及、关系两端、主题簇与两跳材料；无概念时查主题概览和高频关系。反向入口“问助手”用主题名、最多五个概念拼问题，并预选跨书综合模式。 | 用于比较笔记、探索思想关系。传入选中簇/节点的稳定标识，并让回答能返回所据节点或关系。主题摘要、模型判断的关系和书中原文须分开标识。 |
| [跨书回声](../../backend/src/main/java/com/readingagent/modules/echo/CrossBookEchoSkill.java)、[概念索引](../../backend/src/main/java/com/readingagent/modules/graph/index/ConceptIndexer.java)、[图谱社区](../../backend/src/main/java/com/readingagent/modules/graph/community/GraphCommunityService.java) | 新笔记触发关系候选检索和模型判别，达到阈值可直接入图；笔记/札记创建或编辑触发概念索引。社区检测和摘要提供主题视图；读者可移除关系。旧回声不是另一个现役聊天入口。 | 后台负责产出有出处、可纠错的派生关系。聊天侧默认读图，不应为答一次问题而同步重建图，更不应把关联置信度当作人物身份的真实性。 |
| [画像取证](../../backend/src/main/java/com/readingagent/modules/profile/evidence/ReaderProfileEvidenceSkill.java)、[画像顾问](../../backend/src/main/java/com/readingagent/modules/profile/advisor/UserProfileAdvisor.java)、[记忆服务](../../backend/src/main/java/com/readingagent/modules/memory/service/MemoryService.java) | 画像按预设顺序收集阅读行为、书、笔记、回声证据，支持推断与显式偏好；全库助手可召回会话摘要及跨会话记忆，完成后异步整合，提供遗忘入口。单书 RAG 用画像与短历史，不走同一套全库记忆召回。 | 画像回答“怎样陪这个读者读”，记忆回答“以前聊过什么”，两者都不能证明“书里发生过什么”。显式偏好优先；缩小范围时不注入可能含后文的记忆。 |
| [初始计划](../../backend/src/main/java/com/readingagent/modules/plan/service/PlanProposalGenerator.java)、[重排](../../backend/src/main/java/com/readingagent/modules/plan/replan/PlanReplanGenerator.java)、[聊天提案桥接](../../backend/src/main/java/com/readingagent/modules/assistant/service/AssistantStreamService.java) | 初始计划取证、模型排序、规则分配、校验；手动或定时评估可提出未来调整。聊天只传“要重排”的布尔意图，由计划服务建待确认提案；采用或拒绝是另一个操作。 | 计划域保有约束、排程、版本及确认权。要支持“下周每天只读 15 分钟”，对话须交付日期、分钟数等明确条件；否则只能承诺“按现有执行情况评估”，不能声称按指定目标改好了。 |
| [日/周阅读复盘](../../backend/src/main/java/com/readingagent/modules/reading/controller/ReadingReviewController.java)、[会话标题](../../backend/src/main/java/com/readingagent/modules/assistant/service/AssistantSessionTitleService.java)、EPUB 解析与嵌入 | 分别是统计解读、标题生成、供检索的索引基础设施。读后札记本身是读者的作品，不等于 AI 生成的日/周复盘。 | 不必作为 Agent 对用户暴露。统计数字由服务算；生成的解释与读者原话分开；索引不可用时给出明确状态。 |

## 二、哪些结构真的构成 Agent

采用一个可检验而非唯一的工程口径：**谁决定下一步做什么？拿到结果后，谁能据此改变行动？** 预定路径上的模型生成是工作流；模型动态选择工具或行动才体现自主性。参照 [Anthropic 对工作流和 Agent 的区分](https://www.anthropic.com/research/building-effective-agents)。有图、有记忆、类名叫 Skill，都不是充分条件。

全库助手的实际执行链如下。这里的“状态图”是程序执行顺序，不是读者的“知识图谱”；后者只是可查询的数据源之一。

| 结构 | 怎样设计；实际决定权在哪 |
| --- | --- |
| 目标与环境 | [全库请求](../../backend/src/main/java/com/readingagent/modules/assistant/model/AssistantQuestionRequest.java) 有问题、会话、请求 ID、认知模式；没有书、选区、阅读边界或主题簇 ID。用户身份来自服务端。由此可见，它的环境是“这位读者的资料库”，不是“读者正在看的段落”。 |
| 状态与记忆 | 每轮 GatherState 保存问题、模式、预算、待执行/已用工具、结果和补查次数；短期历史、滚动摘要、情景记忆和画像来源不同。读到的画像和记忆不等于检索证据。 |
| 感知与规划 | [Planner](../../backend/src/main/java/com/readingagent/modules/assistant/agent/SpringAiAssistantPlanner.java) 读问题、历史、可选画像，模型产出工具名、查询词和是否建议重排；可以不查。显式 mode 在 planner 返回后才 resolve，不能保证用户选“跨书综合”首轮就规划跨书取证。 |
| 工具与动作 | 白名单仅四种：原文、笔记/札记、阅读概况、概念图谱。Java 执行选中的工具，多个请求可并行；单工具故障可降级为空。重排不在只读工具里，是外层另行创建提案，因此“检索工具只读”不等于“整轮调用零写入”。 |
| 观察与反馈 | [reflectAndRefine](../../backend/src/main/java/com/readingagent/modules/assistant/agent/AssistantSkill.java) 看证据是否为空、综合问题是否覆盖至少两本书等，然后按固定顺序补未用通道。不是再调用模型读证据、发现错认或改写检索词。两本都有材料也不保证两份材料都答对了问题。 |
| 终止与可观察性 | 状态图有终点和转移上限；默认取证预算 6 个计数步骤、4 次工具调用、30 秒、最多 1 轮补查。预算不是整段流式回答的硬截止。节点发步骤事件，记录运行模式、工具数、证据数等；这些是执行轨迹，不是答案质量指标。 |
| 作答与约束 | 汇总证据并编号后生成；过滤伪造的引用标签，界面支持回看来源。全库 facts 可不带引用，故模型生成的图谱摘要也可能以“事实”进入回答。有效标签只证明材料存在，不证明每句推断都受它支持。 |

**判定：** 全库助手是“模型规划首轮工具的受限检索 Agent”，更严格地说是混合架构。单书/章节对话是固定 RAG，回声/画像是固定取证加模型判断，计划是受校验的业务工作流。没有必要把它们升级为多个自主 Agent 才配叫伴读产品。

## 三、用“读到人名记不起来”检验设计

读者在第七章中间选中“甲”，想知道“他上次出现时做了什么？”。**提问对象**是这个名字，**检索范围**应包含本书前文，**防剧透上界**是当前句，**回答形式**是简短提示加出处。这是四个独立决定。“只查选区”会漏掉第三章，“问整本书”会带出第八章；两种回答都可能有引用，却都没满足需求。

1. **今天的断点。** [阅读器](../../frontend/src/features/reader/ReaderPage.vue) 知道当前位置和选区；[抽屉](../../frontend/src/features/chat/AiCompanionDrawer.vue) 把 spine 交给章回顾，没有交给普通书聊。读者只能手打名字，后端也无法区分“眼前这个甲”和后文的同名人物。
2. **可复用的能力。** [单书查询](../../backend/src/main/java/com/readingagent/modules/pipeline/chunk/mapper/BookChunkMapper.java) 已支持 `maxChunkIndex`，同时约束命中与扩展邻块，并对前言等非正文作额外限制。它是包含该块的上界，不是光标位置。[索引锚点](../../backend/src/main/java/com/readingagent/modules/pipeline/parser/SourceAnchor.java) 只有章名、spine、chunk 序号和摘录，不含段落范围/字符位置。不能把 EPUB 的 CFI 或阅读百分比直接当作 chunk 号。
3. **建议交互。** 选中“甲”→“这个人是谁？”→显示“据本书截至此处的原文”。服务端用选区附近的文字消歧，优先找此前直接点名的段落；有证据时简答身份与上次相关出现，给可点回的引文。同名不能消歧就追问；找不到就说“截至这里尚无足够说明”。不自动放宽到全书。
4. **真正需要的局部问答。** “解释这一句”默认只用选区和近邻；“他之前是谁”允许回查前文；“只分析第二部”应能选择目录节点覆盖的范围，而不是靠章标题匹配或假设一个 part 等于一个 spine；章末复盘、全书和跨书各有独立、可见的授权。允许扩大范围时，在提交前说明会包含哪些未读内容。
5. **边界要覆盖所有输入。** 截止点落在块内时，仅纳入截止前文本；无法可靠定位时可退到已确认前文加用户给出的选句，不能默认为整章。历史对话、札记、图谱两端/摘要、跨会话记忆同样可能提前揭示剧情；不能只给原文 SQL 加上界。回跳旧章节与“历史最远进度”也不同，默认以本次发问位置为准。

图谱不是这个案例的前置依赖：一个从不写笔记的新读者也应该查到有原文支持的人物。现有图更接近“读者做过哪些联想”，不是完整的“这本小说有哪些人物、何时出现”。若以后做人物索引，别名、同名消歧、每条关系首次可见的位置，比画出更多节点重要。

## 四、解耦与落地顺序

| 优先级 | 最小改动方向 | 如何验收 |
| --- | --- | --- |
| P0：读者位置到证据 | 保留单书 RAG，不强并后端。让选区菜单和抽屉传入同一份阅读上下文：书/版本、提问对象、允许资料范围、当前位置、剧透策略。后端解析并验证锚点，返回可回跳的证据；收窄范围后隔离旧历史。 | 第三章引入甲、七章光标前再现、同一块后半揭晓秘密、第八章有同名者。无笔记也能回答；前文证据命中，当前块后半及未来证据均不进模型，引用点回正确段落。位置歧义时不静默扩大范围。 |
| P1：打通跨域意图 | 助手管对话，图谱管来源与关系，计划管排程/确认，画像记忆管个性化。主题提问传簇/节点 ID；重排传结构化约束；引用保留原文、个人观点、模型推断的类别与来源。共享这些契约，不共享一个万能提示词、全部历史或所有写权限。 | 同名主题簇不会取错；能从回答回到对应证据。要求“下周 15 分钟”要么预览明确反映条件的提案，要么说明不支持；未确认前活动计划不变。 |
| P2：用评测决定是否增强自主性 | 按任务分组评估：人名/别名、当前句、目录分部、回跳旧章、跨书主题、计划。记录正确证据命中、越界率、引用定位、拒答合理性、耗时与工具次数。只在固定策略确实不够时让模型按缺失证据二次规划。 | 与不经过 planner 的单书路径对照；提升必须是任务完成率提高，而不是工具调用变多。 |

现成基础：[单书集成测试](../../backend/src/test/java/com/readingagent/modules/rag/RagRetrievalIntegrationTest.java) 覆盖章节、命中与邻块上界、前置材料及跨用户隔离；[Agent 单测](../../backend/src/test/java/com/readingagent/modules/assistant/AssistantAgentTest.java) 覆盖补查、降级与引用；[阅读器端到端用例](../../frontend/e2e/chapter-review.spec.ts) 覆盖书聊和章节回顾。它们与“点一个名字，只回忆读到这里的内容”不是同一条验收链。[历史评测](../../eval/results/retrieval-baseline.md) 中六道边界题有两道在 k=5 检出禁引片段；这是[旧提交的检索基线](../../eval/README.md)，不是当前端到端泄漏率，也不能仅凭现有 SQL 宣称产品已防剧透。

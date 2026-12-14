# 07、08：阅读器轻量伴读与断点续读

## 从短答继续读

在索引已就绪、范围为「已读防剧透」的书中，选中人名或句子，选择「这是谁？」或选句解释。桌面端在选区附近打开短答，窄屏在底部显示。自由提问、追溯前文以及显式选择其他范围时仍走原抽屉。短答不自动开启外部搜索。

- 短答和完整对话复用 [BookChatPanel](../frontend/src/features/chat/BookChatPanel.vue) 的同一条 SSE 请求、引用、重试状态与会话。短答从新会话开始，不拼入最近一本书聊的历史。点「继续追问」只切展示形式，不重新提交首问。
- 引用仅可在当前书内预览。有 CFI 时直接定位；否则在对应 spine 内查找唯一的摘录。找不到唯一位置时只打开章节，并明确提示。预览期间不提交翻页进度，不触发章末札记。返回时用原始 CFI 恢复现场。
- 专用人物取证与选句策略沿用 `READING_AGENT_ENTITY_RECALL` 和 `READING_AGENT_EXPLAIN_SELECTION`。开关关闭时界面仍可展示通用路径的回答，不能保证相同的模型调用上限。

## 续读回顾

读者从正常入口重新打开书时，取最近一次保存进度的客户端时间与最近阅读会话结束时间中的较晚者。即使最近读书没有翻页，也不会仅凭旧页码错误弹出提示。按实际经过的 24 小时计天：

| 条件 | 行为 |
|---|---|
| 未满两天、首次打开、已读完、未就绪、恢复章节不一致，或从指定章节 / CFI 进入 | 不提供续读提示 |
| 2～6 天 | 提供可跳过的简短回顾 |
| 7 天及以上 | 提示回顾重要人物、概念和最近进展 |
| 跳过、继续翻页或直接划词 | 收起提示，不发起回顾请求 |

点击「回顾前文」才创建 `intentHint=RESUME_READING` 请求。以本页起始 CFI **之前**的文本定位，不把重新打开后当前页末尾视为已经读完。缺少锚点时回退至已确认的前一章；无可靠材料时给出提示，不调用模型。

[服务端](../backend/src/main/java/com/readingagent/modules/readingagent/engine/ReadingRecap.java) 仅接受锁书、开启防剧透的 READ_SO_FAR 请求。按阅读顺序提供最近至多 4 个正文切片，以及至多 2 条能在此前章节核实原文和 CFI 的短划线。不使用当前章个人记录、自由批注、整章摘要、旧对话、跨会话记忆、外部搜索或写入提案。最多 2 次资料读取、1 次回答生成，不额外投递标题或记忆任务。回顾是局部摘要，不是整书梗概。

## 本地验证

- [后端集成测试](../backend/src/test/java/com/readingagent/modules/readingagent/ReadingAgentStreamIntegrationTest.java)：临时 PostgreSQL、真实 SQL 和 SSE、模拟 Chat，检查当前块裁剪、章节起点、个人划线与重放、无材料直答和拒绝扩大范围。
- [前端单测](../frontend/src/features/reader/readingBrief.spec.ts)：时间阈值、错误恢复位置和小屏宽度。[阅读引擎测试](../frontend/src/features/reader/engine/EpubEngine.spec.ts) 区分页首与页末。
- [Playwright](../frontend/e2e/chapter-review.spec.ts)：实际 EPUB 排版、模拟 API；桌面和移动端验证划词、跳过、查看依据、恢复原页、展开后继续同一会话。

这些测试不代表真实模型的回顾质量或线上的首字耗时。

# 对话入口清册

原清册基线 8a635a2。按页面调用、API 模块、Controller 与持久化服务交叉检查；下列路径均含 /api。旧助手生成与画像 API 已[冻结](../cleanup.md)，不含会话管理和共享组件。未见当前页面调用不等于没有外部兼容承诺。

## 生成

- C = chat_sessions、chat_messages、chat_message_citations（写入并读回；引用来源 books、book_chunks，助手还读 reading_notes、reading_reflections）。
- T = agent_runs、agent_run_steps（写执行和步骤）；网关另记 ai_usage_events，不保证每种生成器都有 runId。
- B = /api/books/{bookId}/chat，A = /api/assistant。问答由用户和 UUID requestId 关联，sessionId 可选；不能跨用户或跨入口借号。SSE 在打开前仍可能发生 HTTP 鉴权、限流或参数错误；打开后 error 为终止事件，断开可无终帧。

| 调用者 → Controller | 实际请求和功能 | 请求号、事件与终态 | 存取、历史 | 回归依据 |
|---|---|---|---|---|
| BookChatPanel（含划词）、AssistantPage、LinkedReadingPanel → agentApi.streamReadingAgent → ReadingAgentController | POST /api/agent/stream，可带 tz；选段、章节、已读、全书、书架、联想 | 同号同上下文；meta → step* → context → token* → done.content，重放仅 meta → done；冲突/进行中 409，失败后同号 410 | C + T (READING_AGENT)，按 scope 取 BOOK 或 LIBRARY 会话和符合边界的历史；联想沿 readingLink 取依据。回答、引用、actions、可选 usage 随提交保存 | ReadingAgentStreamIntegrationTest、agentApi.test、chapter-review.spec、assistant.spec |
| ChapterReviewPanel → chapterApi.streamChapterReview；另有未见页面直接调用的 chatApi.streamBookChat → BookChatController | POST /api/books/{bookId}/chat/stream；本章回顾传 reviewSpineIndex，可带 maxChunkIndex | meta → token* → done.answer 或 error；进行中 409，完成可重放，FAILED 允许同号重试，不套用 410 | C，BOOK；ChatSessionService 取问题前最近完成消息，按书和章节构造 RAG 上下文 | ChatStreamControllerIntegrationTest、GroundedChatStreamServiceImplTest、chatApi.spec、chapter-review.spec |
| 未见当前页面直接调用 → BookChatController.ask | POST /api/books/{bookId}/chat；同步问答 | 同一 ChatQuestionRequest 和占用规则；Result 包裹 GroundedAnswerVO 或异常，非 SSE | C，BOOK；与流入口共享会话和已提交答案 | GroundedChatControllerIntegrationTest、ChatSessionPersistenceIntegrationTest |
| 未见当前页面直接调用 → AssistantController.stream | POST /api/assistant/stream，可带 tz、mode；旧书架助手 | UUID；meta → step* → context → token* → done 或 error；已完成可重放，非可执行轮次 409，无 Agent 指纹和 410 保证 | C + T (ASSISTANT)，LIBRARY；AssistantConversationStore.history 取此前完成消息；可产生计划建议 | AssistantIntegrationTest、AssistantAgentTest |

基线风险：旧助手对已存在 PENDING 仍返回 questionId，服务据此继续生成；订阅取消也可能没有终态回调。Part 6 用短事务认领和独立收尾修正，见 LegacyStreamContractIntegrationTest。不能把主链已有的去重和重启回收保证推断到旧链。书聊面板断流重试复用原号，410 后需读者点击“重新生成”；联想提示返回本书，不自动重发。

## 会话和辅助入口

下表使用上述 B、A 前缀。普通请求返回 Result，不走流、无新的问答请求号。会话查询按登录用户隔离，BOOK 还校验书籍；详情按消息回看，不依赖重发。旧记录可能无 steps、usage、choices 或指纹，历史可读并不代表可走 Agent 重放。

| 方法与路径 | 真实调用者及结果 | 表与验证 |
|---|---|---|
| GET B/sessions | BookChatPanel → chatSessionsQuery，摘要列表 | 读 C；ChatSessionPersistenceIntegrationTest |
| GET B/sessions/{sessionId} | BookChatPanel → getChatConversation，消息、引用及可用轨迹 | 读 C、T；ChatSessionPersistenceIntegrationTest、chatApi.spec |
| DELETE B/sessions/{sessionId} | BookChatPanel → deleteChatSession，成功 data 为 null | 删除所属会话，级联消息和引用；GroundedChatControllerIntegrationTest |
| GET A/sessions | AssistantPage → listAssistantSessions，标题与摘要 | 读 C；AssistantIntegrationTest |
| GET A/sessions/{sessionId} | AssistantPage → getAssistantConversation，消息、引用、动作及可用轨迹 | 读 C、T；AssistantIntegrationTest |
| PATCH A/sessions/{sessionId} | AssistantPage → renameAssistantSession，返回更新摘要 | 更新 chat_sessions；AssistantIntegrationTest |
| DELETE A/sessions/{sessionId} | AssistantPage → deleteAssistantSession，成功 data 为 null | 删除所属会话及关联消息、引用；AssistantIntegrationTest |
| GET A/runs?limit=、GET A/runs/{runId}、GET A/metrics?days= | 未见页面直接调用，分别为执行列表、详情和统计，不只服务旧生成器 | AgentTraceQueryService 读 T；AgentTraceApiIntegrationTest |
| GET /api/ai/usage/runs/{runId} | TurnUsageMeta → getRunCosts，前后台调用和费用 | 校验 agent_runs 归属，读 ai_usage_events；AiGatewayIntegrationTest |
| GET /api/agent/mcp/status | 书聊、助手查工具状态 | 读运行时连接状态，不写会话；chapter-review.spec 模拟该响应，不验证真实 MCP |
| POST /api/agent/links/{sessionId}/close | LinkedReadingPanel 关闭联想，返回布尔值 | 据 chat_messages 更新 chat_sessions；ReadingAgentStreamIntegrationTest |
| POST /api/agent/proposals/confirm | 书聊、助手、联想显式确认，必须提交原 requestId + actionIndex，不接受缺编号的旧请求 | 读已提交回答，写确认回执及对应业务资源；AgentActionProposalIntegrationTest。计划审批仍走计划模块 |

## 退役门槛

1. 生成和历史分开统计路径、客户端版本和错误码，不采集正文。先核实外部脚本、文档和受支持版本，公告兼容期并提供回退路径；无页面引用不是删除证据。
2. B/stream 必须先迁移章节范围、answer、原号重试和中断提示并做双协议回归。同步 B 需提供非流式等价替代；A/stream 需先验证 mode、引用、计划建议和回放，不做无条件重定向。
3. 即使停止旧生成，仍要保留两组会话 CRUD、授权和旧消息读取，直至替代入口完成存量回看、删除和用户隔离验证。诊断接口另核对运维消费者。兼容期结束且确认无调用后再分入口下线，不能整包删除。

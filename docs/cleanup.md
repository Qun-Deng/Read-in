# 清理台账与遗留项

[架构与边界](architecture.md) · [运行与演示](run-and-demo.md) · [回滚](rollback.md) · [归档索引](archive/README.md)

“已移除”指工作树中的文件或符号，不表示回归已通过。评测原判、失败样本、运行指纹和历史记录不在清理范围；只改指向迁移文档的相对链接。两份 worktree 说明是未跟踪的过程稿，删除不会出现在 Git 删除列表中。

## 文档与存储

| 对象 | 处置及保留内容 | 核查方法 |
|---|---|---|
| `docs/part5-worktree-brief.md`、`docs/part6-worktree-brief.md` | 删除临时分工说明；[阅读知识](part5/reading-knowledge.md)、[对话入口](part6/entrypoints.md)、[隔离测试](part6/delivery.md)保留 | 检查文件不存在及无指向旧路径的链接 |
| 审计、旧设计、路线图、合树待办、Part 9 至 12 过程稿 | 移至 [archive](archive/README.md)。Part 7、8 的评测及复现材料留在 eval 原位。修复归档出链及 Part 9 至 12 报告和 Part 12 运行说明的反向链接 | 校验本地 Markdown 文件链接，按变更审查报告仅改路径 |
| 首页 | 只保留架构、最终评测、运行三个入口；原启动、配置、测试、示例迁至[运行手册](run-and-demo.md)，功能、接口、存储行为与图谱迁至[参考](reference.md) | 比对原章节、API 表与配置，检查三个链接目标；成绩由评测负责人提供 |
| `idx_book_chunks_content_trgm` | 保留。回退依赖扩展，未证明依赖该 GIN，也未排除所有其他负载 | [双镜像单书词法探针、未覆盖项与退出条件](trgm.md) |

## 兼容冻结

冻结表示不新增调用和功能，不删除已有契约；安全、隔离和兼容修复仍需回归。Java 使用 `@Deprecated`，未指定删除版本。包注解只表达维护策略，不会自动弃用子包或类型，因此入口单独标记。以下为仓库内静态调用核对，不能证明外部调用量为零。

| 对象 | 剩余消费者与边界 | 回归及退役条件 |
|---|---|---|
| `AssistantController.stream` → `AssistantStreamService` → `AssistantSkill` → `AgentStateGraph` | 冻结 `POST /api/assistant/stream`，仅保留旧协议。当前[书聊与书架生成](../frontend/src/features/agent/agentApi.ts)用 `/api/agent/stream`；旧 skill 还被测试和标签常量引用。不是新 Agent 的回退入口 | `LegacyStreamContractIntegrationTest`、`AssistantIntegrationTest`、`AssistantAgentTest`、`AgentStateGraphTest`。确认外部脚本和受支持客户端已迁移，分路径看匿名计数，公告兼容期后另行审批 |
| assistant 共享代码 | 不整包弃用。[会话 API](../frontend/src/features/assistant/assistantApi.ts)仍操作 `/assistant/sessions`。主链使用 `AgentSseStream`、`CitationFilter`、`EvidenceItem`、`HistoryMessage`、`AssistantCitationVO`、标题服务和阅读工具；旧 chat 也使用 SSE 适配器 | `AgentSseStreamTest`、`ReadingAgentStreamIntegrationTest`、历史读写、重放及用户隔离；结束旧生成不等于可删会话、诊断或模型类型 |
| `modules.profile`、`ReaderProfileController` | 冻结 `/api/profile` 及子路径。[设置面板 API](../frontend/src/features/profile/profileApi.ts)仍读写偏好和刷新，[演示脚本](../infra/demo/seed-demo.ps1)仍写偏好、刷新。旧 `AssistantSkill`、`SpringAiAssistantPlanner` 和 [RagContextBuilder](../backend/src/main/java/com/readingagent/modules/rag/context/RagContextBuilder.java) 仍使用画像适配器。不得给主 Agent 新增画像依赖 | `ReaderProfileIntegrationTest`、`ReaderProfileRefreshIntegrationTest`、`RagContextBuilderTest`、`ProfilePanel.spec.ts`。迁移设置、脚本与所有适配器消费者后再评估 |
| 旧 chat | [章节回顾](../frontend/src/features/review/chapterApi.ts)仍用 `/api/books/{bookId}/chat/stream`，读取 `done.answer`；同步和流式 chat 仍使用 RAG。与 Agent 的 `done.content`、410 规则不能互换 | `ChatStreamControllerIntegrationTest`、`chapter-review.spec.ts`，确认章节范围、历史读取、重试和回退均有等价替代 |

## 并行改动核对

以下按工作树静态对照记录去向，供合并时复核，不是对应模块的验收结论。

| 清理对象 | 替代位置或保留消费者 | 仍需验证 |
|---|---|---|
| `FollowUpQuery`、`FactAnswer`、`ClaimEvidence` 源文件移除 | 书内提问看 `QueryFrame`、`StructuredOutput` 和 `GroundedClaims`；跨书仍有 `ComparisonJudge` 双侧语义 | 指代、换书、时序、错引、截断、旧回答回放及单侧缺失 |
| 原 `executeLegacy` 符号移除 | 查 `ReadingAgentEngine` 中书内查证与其他工具的分流、`GuardedReading`、`TaskRouter`、`EvidenceWorkflow`；不能仅凭改名认定语义分支清完 | 默认和实验配置分别走入口矩阵，核查未知请求、工具白名单、补查、临时开关和历史 trace；不以步骤名判断执行路径 |
| `buildStaticPrefix` 的记忆参数移除 | 静态前缀按范围生成；保留实际记忆装配和检索服务仍调用的 `EvidencePlan`。后台投递另查 `ReadingAgentStreamService` | 真实提示快照、禁用记忆时的读取与后台调用数、独立检索排序 |
| 重复向量处理、EPUB 扫描 | `QueryVector` 供检索与缓存使用；`EpubFileValidator` 在结构检查时读取作者 | 维度、非有限值、服务冷却与词法回退、ZIP 限额和合法旧书 |

## 本次静态复核

从仓库根目录运行 `node --test docs/freeze.test.mjs`，四项通过：首页三链接、相对文件链接、四个任务开关默认值、弃用标记与主 Agent 直接依赖。另对照原 README 的 66 条接口表项，路径均保留；12 份归档稿去除链接目标和归档标题差异后与 Git 基线正文一致。静态检查不覆盖外链、反射、运行时注入或语义效果。

## 交付核查

- 已执行：后端 Maven 离线回归及针对修改模块的复验。一次完整执行 598 项，因命令强制 WARN，4 个检查 INFO 输出的断言失败；恢复默认日志后重跑相关模块。按各类最近一次 Surefire 结果合计 603 项通过，不含显式开启的评测和负载夹具。这是合并回归结果，不是同一构建一次全绿。已覆盖双节点租约、取消和重放。
- 已执行：前端构建、276 项 Vitest、浏览器 49 项通过。另 1 项需临时登录账号，未启用。模拟接口演示见[运行说明](run-and-demo.md)。评测与文档离线检查 55 项通过。
- 已执行：[一次 Mock 压测](../eval/results/part14-load-v1.md)和[隔离历史重放](rollback.md)。旧版没有现行回退所需的全部保护，禁止未经验证直接回退原包。
- 待独立确认：真实读者任务、真人签署的语义复核、真正的发布包降级演练及稳定负载长测。真实模型授权、出站、异常和重跑口径单独记录，见[成绩单](../eval/results/FINAL-SUMMARY.md)。不把未验证项、REVIEW 或服务异常算作通过。

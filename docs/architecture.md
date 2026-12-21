# Read-in 架构设计

[项目首页](../README.md) · [运行指南](run-and-demo.md) · [评测结果](../eval/results/FINAL-SUMMARY.md)

## 三个关键决策

| 问题 | 设计 | 代价与边界 |
| --- | --- | --- |
| 如何避免提前透露后文？ | 服务端先确定可见范围，再检索原文。历史对话只帮助理解指代，不能扩大权限。 | 读者推进进度后需要重新查证。整书模式和本章回顾不等同于已读保护。 |
| 如何判断引文真的支持回答？ | 将复合问题拆开，为各项保留证据空间，再把回答绑定到本轮可见的原句。 | 受保护的事实回答先核验再发布，首字等待可能更长；找到相关段落不等于答对。 |
| 如何避免误写笔记？ | 生成与保存分开。确认时校验原回答、动作序号和载荷，保存后记录回执。 | 断流后先查询请求状态；重送同一确认与重新生成草稿是两种操作。 |

## 请求路径

书内伴读与书架助手共用流式入口。本章回顾单独处理整章内容。下图展示服务端分流、证据处理和确认写入的关系。

```mermaid
flowchart TD
    UI["Vue 阅读器 / 书架"] -->|POST /api/agent/stream| S["ReadingAgentStreamService"]
    UI -->|本章回顾| C["旧 chat / RagContextBuilder"]
    S --> R["服务端范围、请求指纹与租约"]
    R -->|已提交且匹配| P["读取已保存的回答与引用"]
    R -->|新回合| T["ReadingAgentEngine / TaskRouter"]
    T --> D["统计、偏好、续读、选文等专用任务"]
    T --> Q["书内事实 / QueryFrame"]
    Q -->|可查证| E["EvidenceWorkflow / 受限检索"]
    Q -->|指代不明| A["澄清"]
    E --> H["EvidenceRegistry / GranularContextAssembler"]
    H --> G["GroundedClaims / 绑定与核验"]
    T --> B["联想、比较或受限工具调用"]
    D --> F["交付与终态处理"]
    A --> F
    G --> F
    B --> F
    F --> DB[("PostgreSQL / AgentConversationStore")]
    DB --> P
    UI -->|显式确认| X["AgentActionProposalService"]
    X -->|锁定原回答、领域写入与回执| DB
```

看[入口清册](part6/entrypoints.md)区分生成、历史、诊断和确认。上传、S3、队列与索引另见[系统图](part6/architecture.md)。主链的路由代码在 [TaskRouter](../backend/src/main/java/com/readingagent/modules/readingagent/task/TaskRouter.java) 和 [ReadingAgentEngine](../backend/src/main/java/com/readingagent/modules/readingagent/engine/ReadingAgentEngine.java)。不是每轮都经过问题改写、证据核验或模型；步骤名称也不能证明实际发起了调用。

<details>
<summary>书内事实问答：从问题拆分到引文核验</summary>


场景直达任务先由服务端分流。其余书内事实问题不再切换到旧预取循环，已移除 `READING_AGENT_EVIDENCE_PLAN`。历史流协议中的 `LEGACY` 仍是兼容的任务名，不等于执行旧事实引擎。要看 `plan:BOOK_V2` 及后续节点，而不是只看 task。

1. 整本书且未开启防剧透时，使用受书籍权限限制的开放工具路径，保留读章、章节摘要、记忆和逐段输出。启用保护时不走此捷径。明确的选句局部解释沿用流式直达，其余受保护书内查证先核验再发布。
2. [QueryUnderstanding](../backend/src/main/java/com/readingagent/modules/readingagent/engine/QueryUnderstanding.java) 对已过滤的最近四对历史和选文执行一次有界理解。主体与参照只有能追溯到可见输入才保留；无出处的可选标签被舍弃，空备用查询不导致整轮失败。歧义先作为待查线索，而不是直接拒答。[QueryFrame](../backend/src/main/java/com/readingagent/modules/readingagent/model/QueryFrame.java) 保留原问题、独立问法、先后关系、来源要求和待查事项，不携带任何书籍授权。
3. [EvidenceWorkflow](../backend/src/main/java/com/readingagent/modules/readingagent/engine/EvidenceWorkflow.java) 分项查书，只有存在新表达和资源时才补查一次。摘要不足以作答。时序问题额外从可见称谓或事件位置查邻近段落，不能借未读匹配定位。可选补查服务失败时保留原候选，权限失败、预算失败与取消不能走这条降级路径。
4. [装配器](../backend/src/main/java/com/readingagent/modules/readingagent/context/GranularContextAssembler.java) 先为子问保留空间，过长材料使用连续句窗，展示给模型的句子表连同正文、译注标记一起交给核验层。仅允许本回合可见 ID。
5. [GroundedClaims](../backend/src/main/java/com/readingagent/modules/readingagent/engine/GroundedClaims.java) 分开检查依据、问题相关性、范围与完整性。涉及事件先后时要求返回承受者、事件的原句片段和先后判断，不能以同一人物的其他事件代替。首次无支持或不相关时，如尚未补查且有剩余预算，允许针对新材料重审一次；最终发布的正文只与最后一份可见句子表绑定。字面照抄也需审查。机器故障走错误通道，不把格式、额度或服务错误当成“书里没有”。普通书内事实链仍需等待生成和核验；在现有默认预算下，模型通常依次执行理解、可选补查建议、生成、审核。选文局部解释、直接统计和个人偏好等不套用这套协议。

</details>

## 数据边界

| 场景 | 边界与核查重点 |
|---|---|
| 选段、当前章、已读 | 以服务端核实的归属、锚点、章节和已读上界为准。历史仅用于理解，不是原文；不可用旧全书会话补未读事实。检查实际出站片段及首个可见输出，不能只看最终引用。 |
| 整书、书架、图谱 | 全书授权不跨账号。区分版本、正文、译注、笔记和外部资料；图谱线索不是书证。双书比较要核对两侧及比较维度，显式[联想阅读](linked-reading.md)不是比较开关。 |
| 导入与检索 | READY 可能仅有词法索引。PGroonga 可选，仍有词法回退；[索引核查](trgm.md)。候选、实际装入的句子、支持主张的证据和最终引用须分开检查。 |
| 记忆与工具 | 跨会话记忆不可用于绕过阅读进度。主 Agent 不接入旧画像适配器。MCP 需工具可用、用户授权且范围允许；关闭联网搜索不等于关闭远程模型、向量或后台调用。 |
| 写入 | 模型只提案。卡片确认须绑定已完成回答和原始载荷，允许的编辑字段另验；计划仍单独审批。详见[笔记和札记](part5/reading-knowledge.md)。 |
| 交付 | SSE 打开不代表已提交；读取同号结果与重新生成不同。分开核对读者看到的内容、数据库终态、执行记录和网关账本；服务失败不能算证据不足。见[生命周期](agent-lifecycle.md)和[对账](part6/operations.md)。 |

## 默认配置

未覆盖环境变量时，选文解释、直接统计开启；专用人物回查、双书比较、长中文词法扩展、网关分层路由、网关预算和跨实例共享限流关闭。独立后端默认不启用 MCP，Compose 的 `full` 默认启用服务。实际部署另查进程环境和挂载配置，不根据实验报告推断。核对 [application.yml](../backend/src/main/resources/application.yml)、[Compose](../docker-compose.yml) 和[变量表](run-and-demo.md#models)。

## 相关资料

- [运行与演示](run-and-demo.md)、[读者功能与接口](reference.md)、[划词和续读](inline-reading.md)。
- [并发与恢复](part13-reliability.md)、[密钥轮换与性能边界](part14-performance-security.md)、[回滚步骤](rollback.md)。
- [清理台账、兼容冻结与遗留项](cleanup.md)、[历史材料](archive/README.md)。历史评测不作为新版本验收。

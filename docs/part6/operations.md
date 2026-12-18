# 对账与开关

## 先判定是否已提交

1. 从请求体取 requestId，从 meta 取 sessionId。对照[入口清册](entrypoints.md)确认 URL；书聊、书架与联想同走 Agent，具体任务看 context.task、联想步骤看 linkStep。旧助手的 done.answer 不等于 Agent 的 done.content。章节回顾用 reviewSpineIndex，不能仅凭 BOOK 会话判断链路。
2. 在当前用户的会话详情找同号 **ASSISTANT** 的 status。USER 已完成不代表有回答。COMPLETED 是提交事实；PENDING 不再并发执行；FAILED 的后续动作按入口决定。HTTP 200、收到部分 token、服务端写入 done 均不能单独证明读者已收到完整回答。
3. 用 GET /api/assistant/runs/{runId} 核对 agentName、sessionId、requestId、执行状态和步骤。没有 usage.runId 时从 GET /api/assistant/runs?limit=30 按会话和请求号查找。重放不建新执行；旧记录可能没有轨迹。再用 GET /api/ai/usage/runs/{runId} 对照逐次调用。以上查询均需登录，不跨用户拼接。
4. 排障时在授权的只读环境按下例绑定参数，不导出聊天内容或供应商报错。消息、执行、调用可能分别缺行；统计轮数时不要把联结后的行数当作执行次数。

```sql
SELECT a.request_id, a.session_id, a.status AS answer_status,
       r.id AS run_id, r.agent_name, r.status AS run_status, r.duration_ms,
       e.id AS event_id, e.task_kind, e.phase, e.call_type, e.status AS call_status,
       e.usage_source, e.total_tokens, e.cost_usd, e.latency_ms, e.first_token_ms
FROM chat_messages a
LEFT JOIN agent_runs r ON r.user_id = a.user_id AND r.session_id = a.session_id
                      AND r.request_id = a.request_id
LEFT JOIN ai_usage_events e ON e.user_id = a.user_id AND e.request_id = a.request_id
                           AND e.session_id = a.session_id AND e.run_id IS NOT DISTINCT FROM r.id
WHERE a.user_id = :user_id AND a.request_id = :request_id AND a.role = 'ASSISTANT'
ORDER BY r.id, e.id;
```

若已删除会话，查询可能为空；不能推断此前没有调用。旧章节没有 agent_runs，流式模型调用按用户、会话、UUID 关联；同号失败后再试可能有多条事件。无归属的旧事件不按相邻时间猜测归属。

## 故障定位

- AgentSseStream 记录 chain、三个 ID、stage、outcome、code 和 elapsedMs。ADMISSION 是范围校验、认领与开始阶段，HISTORY 是读历史，EXECUTION 包含规划和取证，ANSWER 是消费回答流，VALIDATION 与 COMMIT 分别为核验和提交，REPLAY 是读取已提交答案。进一步细分取证看 agent_run_steps。未分配的 ID 可空；不写问题、原文、笔记、提示词、密钥或异常消息。
- SERVLET_TIMEOUT 是连接超时，MODEL_TIMEOUT 是流超时，DEADLINE 表示收到业务 504（如执行预算耗尽）。DISCONNECTED、SEND_FAILED 的 code=0 是日志标记，不是 HTTP 状态。COMMITTED 与传输异常可同时出现。日志耗时从建立流开始，执行耗时从创建执行前开始；done.usage.durationMs 是写入前快照，不能要求三者相等。
- 主链重启回收以持久化事实为准，不产生模型调用或动作；旧助手的实时取消会结算，但不扩展重启扫描。旧书聊流按 BOOK_CHAT、CHAPTER_REVIEW 区分，COMPLETED 包括读取已完成的回答，不推断新生成。各入口失败后不要自动换号或自动重发。

## 用量口径

- 正常的直接统计任务 DIRECT_STATS 明确跳过模型，记 ZERO_CALLS。缺少账本事件、轨迹或 usage 的其他情况不是零费用证据。按调用的 usageSource 区分 ACTUAL、ESTIMATED、UNKNOWN；只有存在定价和可用用量时才有估算金额，PRICED 也不是供应商发票。
- 成功、失败、取消、预算拦截和熔断都可能留下事件。流中途失败保留已收到的供应商用量，缺失时仅在有部分文本时估算；首字前无用量则未知。已有输出后不拼接备用模型。检查 fallbackUsed，区分同轮不同尝试；BUDGET_BLOCKED 不是供应商调用。
- 回答快照汇总成功的前台调用。按 run 查询含失败尝试和可能稍后入账的 TITLE、MEMORY 等后台事件；前后台分项有未知价格时可为 null，totalCostUsd 仅累加可用金额。按用户汇总也要结合 unknownUsageCalls 等计数。故障后不补记假用量。不记录正文来复算。
- 默认 AI_RATE_LIMIT_ENABLED=true，每个实例按用户每分钟 20 次、最多 3 条并发流。Part 13 起，所有实例同时启用 AI_RATE_LIMIT_SHARED 可以共享计数。AI_GATEWAY_BUDGET_ENABLED 开启时使用 PostgreSQL 原子预留、UTC 日/月及未知用量隔离，不再靠已成功记录决定放行。参见 [多实例与对账](../part13-reliability.md)。

## 实验与回退

核对来源：[application.yml](../../backend/src/main/resources/application.yml)、[Compose](../../docker-compose.yml)、[TaskRouter](../../backend/src/main/java/com/readingagent/modules/readingagent/task/TaskRouter.java)。下表中 READING_AGENT_EXPLAIN_SELECTION 和 READING_AGENT_DIRECT_STATS 默认 true，其他列出的开关默认 false。每次只验证一个变量，在隔离环境重启对应进程；关闭后重启并用新请求复测，旧号重放不反映新路由。

| 开关 | 启用条件与验证 | 关闭后的路径 / 清理门槛 |
|---|---|---|
| READING_AGENT_EXPLAIN_SELECTION | 单书防剧透、有效选区、无联网与图谱锚点，匹配解释意图 | 通用路径；选区越界、引用和延迟回归过关才考虑固化 |
| READING_AGENT_ENTITY_RECALL | 同样的保护边界，选人名或已读范围明确姓名问句 | 通用路径；核对同名、缺进度、未知和拒答后再决策 |
| READING_AGENT_CROSS_BOOK_COMPARE | 可解析的双书比较请求，无选区或图谱锚点 | 通用路径；先验重复书名、失效澄清与缺证据。不是关闭显式 readingLink |
| READING_AGENT_DIRECT_STATS | 书架无锁书、无锚点、无联网、无提示且可解析的统计问句 | 通用路径；时区、日期边界、零调用与混合问句回归 |
| RETRIEVAL_PASSAGE_BIGRAMS | PGroonga 下长中文查询的词法模式或词法回退 | 原词法查询，无需重索引；独立检索评测确认收益与误召回 |
| AI_GATEWAY_ROUTING_ENABLED | 另配可用提供商、路由和备用项，验证首字前降级、BYOK 隔离 | 默认系统路由；确认所有任务有可用替代且不串用户后再清理配置 |
| AI_GATEWAY_BUDGET_ENABLED | 账本和价格可用，测试单轮、日、月及后台软降级 | 关闭预算拒绝，不停账本和限流；验证误拦与漏记后再评估 |

预算启用后的默认限额为单轮 30,000 tokens / 0.25 USD，每日 200,000 tokens / 2 USD，每月 20 USD，后台软降级阈值 80%。AI_GATEWAY_STREAM_USAGE_ENABLED 默认 true，不兼容时可关闭供应商流用量请求并核对估算比例。MCP_ENABLED 在独立后端默认 false、full Compose 默认 true；还需可用的工具服务及用户显式联网许可。Tavily 另需密钥。关闭 MCP 不是模型网络隔离。见[运行与演示](../run-and-demo.md)。

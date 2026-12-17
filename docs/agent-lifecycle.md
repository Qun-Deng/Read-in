# 05：流式请求的终态、重试与故障恢复

适用于 `POST /api/agent/stream`，不改变旧版助手、章节回顾或计划审批协议。请求有两条关联记录：回答在 `chat_messages`，执行在 `agent_runs`。用户问题写入时已完成，不应将问题也标记为失败。

| 情况 | 回答 | 执行 | 同一请求重试 |
|---|---|---|---|
| 正在决策或生成 | PENDING | RUNNING | 409，不并发启动第二次执行 |
| 客户端断开或停止 | FAILED | CANCELLED | 410，不自动重新生成 |
| 超时、上游异常、生成空回答 | FAILED | FAILED | 410，需要新尝试 |
| 已提交、尚未送达 done | COMPLETED | COMPLETED | 返回已存回答、依据、提案和用量 |
| 生成后标题或记忆任务投递失败 | COMPLETED | COMPLETED | 保留已经提交的事实 |

## 终态竞争

[流服务](../backend/src/main/java/com/readingagent/modules/readingagent/service/ReadingAgentStreamService.java) 分开处理传输关闭与本轮持久化。取消通知可以早于执行记录创建；即使规划模型尚未返回也能处理。订阅在开始发流前登记，取消时释放；回调只释放一次并发许可。最终提交、取消、异常只有一方能认领收尾。提交已认领时，后续断开不能把该回答反转为失败。

消息更新要求旧状态为 PENDING，执行更新要求旧状态为 RUNNING。回答、引用与用量快照在同一个事务提交；Trace 是单独的可恢复记录。取消前无供应商用量时不能假设费用为零，已收到部分文本时网关可按现有规则估算。主动终止流不保证已经发出的同步上游调用马上结束，也不能承诺供应商不计费。

## 断网与确认

- 连接中断不等于生成失败。书内面板“重试”先复用 ID 和原始范围，不能跨阅读上下文回放。重复收到同一回答时，按请求 ID 替换当前缓存中的问答对。
- 只有同一上下文、服务端已确认 FAILED 时才返回 SSE 错误码 410。读者明确选择“重新生成”后才换 UUID。409 不会触发自动换号。
- 札记、批注、图谱卡片携带原始回答的 requestId 和 actionIndex（从 0 开始）。后端核对所属用户、已完成回答、提案类型及 JSON 内容，并锁定回答行。业务写入与 V37 的卡片回执一起提交，重试返回第一次的资源 ID。没有这两个字段的旧客户端仍可请求，但没有按卡片去重保证。阅读计划使用原计划审批流程。

## 服务重启

[恢复任务](../backend/src/main/java/com/readingagent/modules/readingagent/service/AgentTurnRecovery.java) 启动后默认 15 秒首次运行，之后每轮结束 60 秒再运行。V44 新回答按数据库时间持有 60 秒执行租约，由原实例默认每 2 秒续约并检查取消。只有旧回答和运行轨迹沿用过期阈值 `max(5 分钟, 2 × chat.stream.timeout-ms)`。每轮消息和执行各最多 100 条，使用 `FOR UPDATE SKIP LOCKED`。跨实例状态、取消和过期提交规则见 [Part 13](part13-reliability.md)。

1. 只有能由请求指纹或关联的 READING_AGENT 执行识别的超时回答才被结算为 FAILED，包括事务已创建问答、尚未写 Trace 时进程退出的情况。
2. 按用户、会话、请求匹配超时运行。已保存回答恢复为 COMPLETED；断开记录恢复为 CANCELLED；其他失败或已删除会话遗留的运行恢复为 FAILED。仍在等待中的回答由消息批次先处理。
3. 恢复不删除历史，不重发模型请求，不执行提案，不补造用量。缺失精确结束时间时按回收时刻估算耗时，不宜将这类样本用于正常响应延迟统计。

## 验证

从 `backend` 执行以下测试，使用临时 PostgreSQL、可控模型和 Servlet 异步事件，不需要付费模型：

```powershell
.\mvnw.cmd test "-Dtest=ReadingAgentStreamIntegrationTest,AgentActionProposalIntegrationTest,AiGatewayServiceTest,AgentUsageMigrationTest"
```

覆盖决策阻塞、首字前后断开、超时后重复关闭、提交后丢失响应、重新进入、反复回收、已删除会话、取消时的用量归属、并发确认同一卡片及内容不一致。恢复测试通过构造不同持久化阶段模拟进程退出，不是生产环境断电实验。

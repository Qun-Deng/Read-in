# Part 13 · 后端并发与恢复

目标是验证两个服务实例共享 PostgreSQL 时的业务结果，不承诺 HTTP、SSE 或 RabbitMQ 网络只投递一次。无 Redis、无粘性会话要求。数据库、对象存储和消息代理本身仍是外部依赖，这不是高可用集群或生产容量报告。

## 1. 单次调用的费用

每个同步 Chat、流订阅、网关回退和 Embedding 批次按独立尝试决定是否放行。requestId 代表一轮业务请求，call_id 代表一次模型尝试；一轮通常有多个 call_id。重放已提交回答不会进入模型网关。回退必须另取额度，BYOK 不跨供应商回退。

~~~text
预算关闭或豁免 -> 只记原用量账本
准备调用 -> RESERVED -> IN_FLIGHT -> SETTLED
                |            |
                |            +--> REVIEW -> 有凭据才能对账
                +--> RELEASED（确认没有发出）
~~~

1. [BudgetReservations](../backend/src/main/java/com/readingagent/modules/ai/gateway/BudgetReservations.java) 使用 REQUIRES_NEW、READ COMMITTED 短事务。有平台限额时先按平台、再按用户获取事务级 advisory lock。等待锁结束后用新的语句快照读取消费视图并检查本轮、UTC 日/月、后台软降级及平台日限额。预留成功提交后才允许发起调用，锁不跨模型 I/O。不依赖失败时返回零值的历史统计查询。
2. 文字按 UTF-8 字节加消息、工具定义和参数开销估算，输出按请求上限、委托默认值或 4096 预留。Embedding 按整批文本估算。平台池不计 BYOK，用户侧默认豁免 BYOK；无用户上下文的系统任务共享空用户桶，解析任务显式绑定书籍所有者。费用预算启用而价格不可解析时拒绝，不假定免费。
3. 熔断器允许后在调用供应商之前把 RESERVED 改为 IN_FLIGHT。未发送的预留 30 秒后可回收，已发送 10 分钟后仍未知的仅转 REVIEW。默认每分钟扫描 200 条。失败、取消、缺完整用量或账本写入失败时保守占用。取消不是免单凭证。
4. 成功且用量完整时，结算与 ai_usage_events 写入同一事务；条件更新和唯一 call_id 阻止重复结算。结算写入失败不再次调用供应商。历史与未预留的调用按原账本计入，不重复累加已关联记录。预算窗口按发起日计算，未结项在相应窗口内保留。用户预算视图包含未结预留，调用统计保留原始观测，二者不是同一个数字。
5. 人工核对供应商凭据后，可由受信任的维护代码调用 reconcile(callId,tokens,usd,receipt)，只能变更 REVIEW 一次。没有面向用户的改账接口。保留原调用观测和对账凭据；进程崩溃导致无观测时不伪造 usage 事件。

并发保证针对**已配置的价格与预留边界**，不是供应商账单的数学上界。真实分词、工具协议开销、供应商换模及隐式重试都可能产生差额。应用配置将 Spring AI 重试限制为一次，动态路由客户端在预算开启时也关闭内部重试。不要同时打开供应商 SDK 的隐藏重试。所有节点必须使用相同配置、价格和数据库。预留事务需要额外连接，连接池饱和时可能拒绝请求，应在 Part 14 验证。

## 2. 跨节点执行

| 操作 | 行为 |
|---|---|
| POST /api/agent/stream | 原指纹与请求锁继续生效。进行中或参数不同返回 409，失败请求返回 410，已完成的请求重放持久化回答 |
| GET /api/agent/requests/{requestId} | 查询自己的新主链请求：PENDING、CANCELLING、CANCELLED、FAILED、COMPLETED。不存在、他人或无租约的老记录返回 404 |
| POST /api/agent/requests/{requestId}/cancel | 记录持久化取消意图，重复调用返回当前状态，不回滚已提交回答 |

V44 在创建助手消息时写入实例 UUID 与 60 秒租约。执行实例默认每 2 秒批量续约并检查取消。提交条件为本人、原实例、未过期、PENDING 且未请求取消。即使模型在取消后返回，也不能把它写为完成。连接断开、错误、完成由进程内 CAS 选收尾方，数据库条件更新作最终裁决。执行实例掉线后只结算过期记录，不接管仍在运行的流、不自动重发模型。确认写入仍按 requestId + actionIndex 加行锁并复用回执。

已发出的同步 HTTP 调用可能继续执行并计费，SSE 也不能保证客户端在取消前未见任何部分内容。取消状态查询不是流的断点续传协议。旧助手和章节回顾保留原生命周期，不被新租约接管。

## 3. 消息与文件

- V46 Outbox 每次用 SKIP LOCKED 原子领取一行，单独的 claim_id 保护完成及失败写入。等待 publisher confirm 时不持有领取事务。仅收到 ACK 且没有 mandatory return 才确认发布。领取进程崩溃后 60 秒可重新领取。明确失败线性退避至 60 秒，默认 12 次后转 DEAD。修复路由或载荷问题后由运维审核重投，保留原 event_key。
- 发布确认后进程退出、消费提交后 ACK 丢失都可能重复投递。消费者在业务事务中以 consumer_name + event_key 去重；消费失败回滚，按监听器重试后进入 RabbitMQ 死信队列。DEAD 是发布方状态，DLQ 是消费方队列。索引提取完成后锁定来源并重读文本，旧提取不覆盖新版本。
- EPUB 对象先上传，书籍与 PENDING 解析任务一起提交。明确回滚时补偿删除，提交结果未知时不贸然删除。提交后才投递解析消息；代理不可达时保留 PENDING，恢复任务默认 2 分钟后可再次投递。对象存储与数据库不是分布式事务，上传后、登记前进程崩溃仍可能留下孤儿文件。
- 解析以数据库 attempt_count 为单调代次，每次领取递增。每 20 秒续写活跃时间，过期回收使用状态和代次条件。旧任务不能覆盖新代次的失败状态；写索引前先锁定同一代次 INDEXING 行，验证通过才允许删除旧切片。任务崩溃恢复可能重复计算，但不会重复提交旧结果。

## 4. 双实例验证

默认不开平台预算或共享限流。双实例覆盖文件启用网关预算及共享限流，两个后端映射到宿主机 8080 和 8082，默认使用同一组 PostgreSQL、RabbitMQ、SeaweedFS 和 JWT 密钥。仅为独立部署模板，不包含负载均衡。若另加只覆盖 backend 的本地模型配置，务必给 backend-b 同步相同参数。不要对已运行的正式项目直接启动第二套同端口服务。

~~~powershell
docker compose -f docker-compose.yml -f docker-compose.dual.yml --profile full config --quiet
~~~

共享限流在每用户短锁内检查最近 60 秒请求数和活跃流数。释放流不删除频率记录；流许可每 15 秒续约，90 秒过期。数据库不可用不退回节点内计数。计划扫描和图谱补建用有时限的互斥租约，仅抑制重叠执行，不保证每周期严格一次。恢复和发布任务按行竞争。租约超时后旧进程可能继续计算，业务写入仍应独立保证幂等。

在 backend 目录运行以下命令。测试使用临时容器、回环模型和独立随机端口，双节点测试启动两个真实 Spring Web 上下文和两个连接池，共享同一临时 PostgreSQL，不需要正式凭据。

~~~powershell
.\mvnw.cmd -o -q "-Dtest=BudgetReservationsIntegrationTest,DualNodeIntegrationTest,ReadingAgentStreamIntegrationTest,AgentActionProposalIntegrationTest" test
.\mvnw.cmd -o -q "-Dtest=DomainOutboxPublisherIntegrationTest,PipelineIntegrationTest,NoteCreatedEchoRabbitIntegrationTest,ConceptIndexerIntegrationTest" test
~~~

### 本轮结果

2026-12-17，后端提交 6e3ff3c。JDK 21，PostgreSQL 17 + pgvector、RabbitMQ 4.1、SeaweedFS 4.56。如下 28 个测试类共 128 项，0 失败、0 错误、0 跳过。另在既有 dev 隔离库上只读验证一次 Part7FixtureIT。不是全仓 CI，也不是压力测试。

| 场景 | 观测 |
|---|---|
| 两个独立连接源、12 个线程、24 次申请 | 每次预留 200，日上限 1000，恰好放行 5 次。两个节点并发结算其中一笔为 50，落账 1 行，剩余占用合计 850 |
| 已订阅后取消、失败后回退 | 未订阅不预扣，未知开销保留；回退额度不足时未触达备用模型 |
| 两个 Spring HTTP 实例 | A 发起、B 查询和取消；他人不可操作，旧号返回 410。另一已完成请求在 B 重放，仅发生一次上游调用和结算 |
| 故障后旧执行者返回 | 已过期的问答不能续期或提交。解析 worker 在模拟失效后晚返回，不改变新代次切片主键 |
| RabbitMQ 和 Outbox | 重复消息只产生一次业务处理；失败消费重试后进死信队列；无绑定的 ACK 不当作成功；过期领取者不能标记已重新领取的事件 |
| 乱序知识事件 | 旧文本提取晚于新文本完成，最终图谱仅保留新概念 |

完整复测命令（从 backend 目录执行）：

~~~powershell
.\mvnw.cmd -o -q "-Dtest=DomainOutboxPublisherTest,DomainOutboxPublisherIntegrationTest,PipelineProcessorTest,PipelineIntegrationTest,PipelineStatusIntegrationTest,NoteCreatedEchoProducerTest,NoteCreatedEchoHandlerIntegrationTest,NoteCreatedEchoRabbitIntegrationTest,KnowledgeSourceHandlerTest,RabbitMqConfigTest,PlanReplanSchedulerTest,DualNodeIntegrationTest,ReadingAgentStreamIntegrationTest,AgentActionProposalIntegrationTest,AgentSseStreamTest,AiRateLimiterTest,BudgetReservationsIntegrationTest,AiGatewayServiceTest,AiBudgetGuardTest,AiGatewayIntegrationTest,InterruptedUsageContractTest,BookUploadIntegrationTest,BookServiceImplTest,ConceptIndexerIntegrationTest,SpringAiEmbeddingClientTest,TokenUsageEstimatorAndPricingTest,UserAiModelRouterTest,AgentUsageMigrationTest" test
~~~

两个 HTTP 实例运行在同一个 JVM 内，不是跨物理主机实验。测试通过强制租约过期、阻塞回调、重复投递、忽略已完成响应再重放来验证故障边界；未模拟断电、网络分区或真实供应商收费争议。

## 5. 只读排查

~~~sql
SELECT state, count(*), min(created_at) AS oldest, sum(reserved_usd) AS reserved
FROM ai_budget_reservations WHERE state IN ('RESERVED','IN_FLIGHT','REVIEW') GROUP BY state;

SELECT r.call_id, r.state, r.phase, r.created_at, r.reserved_tokens, r.reserved_usd,
       r.charged_tokens, r.charged_usd, u.status, u.usage_source
FROM ai_budget_reservations r LEFT JOIN ai_usage_events u USING (call_id)
WHERE r.state='REVIEW' OR r.charged_tokens>r.reserved_tokens OR r.charged_usd>r.reserved_usd
ORDER BY r.created_at LIMIT 100;

SELECT event_type, status, count(*), min(next_attempt_at) FROM domain_outbox
WHERE status<>'PUBLISHED' GROUP BY event_type,status;

SELECT status,count(*),min(updated_at) FROM parse_jobs WHERE status<>'READY' GROUP BY status;
~~~

升级时先排空旧节点和未完成流，统一部署 V43–V46 及后端，再打开共享开关。不要混跑不检查租约或预留的旧版本。异常时暂停新增请求，核对在途调用与事件，保留迁移表和账本；关闭预算会绕开保护，不是对账手段。

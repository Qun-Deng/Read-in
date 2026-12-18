# Read-in：系统与故障边界

[入口表](entrypoints.md) · [对账与开关](operations.md) · [演示与验收](delivery.md)

## 系统架构

```mermaid
flowchart LR
    UI["Vue 桌面端 / EPUB.js"] -->|JWT + JSON / SSE| API["Spring MVC 鉴权与入口限流"]
    API --> Books["书籍、进度、笔记"]
    Books --> S3["S3 兼容对象存储"]
    Books --> MQ["RabbitMQ"]
    MQ --> Worker["解析与索引 Worker"]
    Worker --> S3
    Worker --> Emb["EmbeddingClient"]
    API --> Agent["Reading Agent / 证据与范围校验"]
    API --> Old["旧 chat / assistant 与历史会话"]
    Agent --> Tools["阅读工具 / 检索"]
    Tools --> Emb
    Tools -. 显式授权 .-> MCP["可选 MCP 搜索"]
    Agent --> Gateway["AI Gateway"]
    Old --> Gateway
    Gateway --> Model["系统模型或个人配置"]
    Worker --> DB[("PostgreSQL / pgvector")]
    Books --> DB
    Tools --> DB
    Old --> DB
    Agent --> DB
    Emb --> Ledger["用量账本"]
    Gateway --> Ledger
    Ledger --> DB
```

会话和执行共用数据库，不共用提交边界。问答正文、引用与用量快照以回答事务为准；执行步骤和逐次调用另记。正文不得写入诊断日志。旧会话接口仍是当前页面的历史入口。

## 上传到索引就绪

```mermaid
sequenceDiagram
    actor R as 读者
    participant B as BookService / PipelineService
    participant S as 对象存储
    participant D as PostgreSQL
    participant Q as RabbitMQ
    participant W as PipelineProcessor
    R->>B: POST /api/books/upload (EPUB)
    B->>B: 校验格式、归属和重复文件
    B->>S: 存原书
    B->>D: 书籍与 PENDING 任务
    B->>Q: 发布 bookId、userId、jobId
    B-->>R: 返回上传结果（不等于已就绪）
    Q->>W: 消费任务
    W->>D: 核对归属并认领 PENDING → PARSING
    W->>S: 读取并解析 EPUB
    W->>D: INDEXING
    W->>W: 分块向量化，嵌入不可用则降级词法索引
    W->>D: ChunkIndexWriter 替换块并置 READY
    R->>B: GET /api/books/{bookId}/parse-status
    B-->>R: READY 或当前状态
```

任务提交后再发布，消息代理不可达时保留 PENDING 待恢复；解析永久错误或耗尽重试可标记 FAILED。仅对 FAILED 使用 parse-retry。READY 并不保证一定用了向量检索，也不代表可向外部发送原文。

## 划词到查证返回

```mermaid
sequenceDiagram
    actor R as 读者
    participant UI as BookChatPanel
    participant A as ReadingAgentStreamService
    participant D as 会话与轨迹
    participant E as Engine / Tools
    participant G as AI Gateway
    R->>UI: 在已读范围选择片段，要求解释
    UI->>A: POST /api/agent/stream，UUID + scope + selection
    A->>A: 校验所属书与可见边界
    A->>D: startTurn，指纹与 PENDING
    A-->>UI: meta（sessionId、requestId）
    A->>D: startRun，按范围读取可用历史
    A->>E: 执行任务，携带 runId 与截止时间
    opt 需要模型决策
        E->>G: 规划或评估，逐次记账
    end
    E->>E: 检索、裁剪可见证据
    E-->>A: 步骤、证据和回答流
    A-->>UI: 可见 step*，然后 context
    opt 需要模型回答
        E->>G: 流式生成，记录用量来源
    end
    A-->>UI: 过滤后的 token*
    A->>D: 校验后提交回答、引用、动作与可选用量
    A->>D: 独立结算执行轨迹
    A-->>UI: done.content 与 citations
    R->>UI: 预览依据并返回原阅读位置
```

这是主链成功路径，不假设实验路由已打开。只在有可核验依据时展示相应来源；没有依据时不应把模型输出当作书中原文。本章回顾使用另一条流，见入口表。

## 断流到恢复

```mermaid
sequenceDiagram
    actor R as 读者
    participant UI as 书聊面板
    participant A as Agent 服务
    participant D as PostgreSQL
    participant J as AgentTurnRecovery
    A--xUI: HTTP 中断，未收到 done
    alt 取消或超时先认领收尾
        A->>D: 回答 FAILED，执行 CANCELLED 或 FAILED
    else 提交已成功
        A->>D: 保留 COMPLETED，不回滚
    else 进程退出
        J->>D: 到期后只结算可识别的 Agent 记录
        D-->>J: 已提交则修复轨迹，遗留 PENDING 置失败
    end
    R->>UI: 点击重试
    UI->>A: 原 UUID 和原上下文，可附 meta 的 sessionId
    A->>D: 检查用户、指纹、会话和提交状态
    alt 正在执行或上下文不符
        A-->>UI: error 409，不启动第二次生成
    else 已提交且可重放
        A-->>UI: meta → done，不重发模型请求
    else 同上下文且已失败
        A-->>UI: error 410
        R->>UI: 明确点击重新生成
        UI->>A: 新 UUID，开始新尝试
    end
```

没有任何请求记录时，重试仍可能首次执行。恢复任务默认启动 15 秒后首次运行，间隔 60 秒；V44 新回答依数据库租约判断，旧回答及运行轨迹才使用 max(5 分钟, 2 × 流超时)。不接管旧助手或章节任务。更多见[生命周期说明](../agent-lifecycle.md)。

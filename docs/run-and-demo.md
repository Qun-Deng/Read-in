# 运行与演示

**[观看或下载 Read-in 项目演示（MP4，7:12，约 21 MB）](media/Read-in-demo.mp4?raw=1)**

使用《罗杰疑案》和《献给阿尔吉侬的花束》两本完整 EPUB，实际调用后端、模型和 MCP。每章先介绍技术实现，再展示操作。部分等待已压缩，视频时长不代表响应延迟。仓库不包含这两本书的文件。

| 时间 | 内容 | 观察点 |
| --- | --- | --- |
| 00:06 | EPUB 入库与阅读 | 文件上传、异步解析、目录定位 |
| 00:49 | 划线语义 | 用红色标记找回读者的疑问 |
| 01:53 | 防剧透对照 | 同一页、相同问题，分别在已读和整书范围提问 |
| 03:10 | 资料与图谱 | 笔记、札记和概念来源 |
| 03:57 | 跨书问答 | 展开工具轨迹，核对两本书的划线和札记 |
| 04:40 | 计划与复盘 | 区分计划提案、确认生效和实际阅读时间 |
| 05:24 | 记忆与用量 | 回查原会话、停用与恢复记忆、查看调用成本 |
| 06:08 | MCP 联网 | 展开搜索记录，在作者官网核对首版信息 |

## 用 Docker 启动

准备支持 Linux 容器的 Docker Compose 和宽度至少 1024 CSS 像素的桌面浏览器。以下命令在仓库根目录执行。

1. **准备配置。** 首次使用 PowerShell 执行 `if (!(Test-Path .env)) { Copy-Item .env.example .env }`。已有配置直接检查，不覆盖。
2. **设置凭据。** 将至少 32 个随机字节编码为 Base64，填入 `JWT_SECRET`。替换数据库及消息队列密码；`S3_ACCESS_KEY`、`S3_SECRET_KEY` 必须与 `infra/seaweedfs/s3.json` 的对应身份一致。
3. **选择模型。** 核对 `OPENAI_BASE_URL`、`OPENAI_API_KEY`、`CHAT_MODEL` 和 `EMBEDDING_MODEL`。若对话供应商不提供嵌入服务，另配[本地嵌入](#models)。不需要联网工具时设 `MCP_ENABLED=false`。
4. **启动服务。** 执行下列命令，等待前后端就绪。

```sh
docker compose --profile full up -d --build
docker compose --profile full ps
```

访问 `http://localhost:5173`，后端默认端口为 `8080`。完成试用后可用 `docker compose --profile full stop` 停止服务。

> 关闭联网搜索不会关闭远程模型。上传索引、摘要和图谱也可能发送书籍片段并产生费用。请先确认允许处理的书籍、供应商和费用上限。离线测试应使用本地替身并阻断外网。

## 演示验收

1. 选用有权处理的 EPUB。停在前面章节，关闭联网，新建对话，询问后文的可核对细节。
2. 保持阅读位置不变，切换「整本书」，新建对话原样再问。比较回答和引文；整书权限不保证一定检索到相关段落。
3. 开启「联网查背景」查出版信息。结合工具轨迹、联网依据和原网页核对结果，不能仅凭开关判断是否成功。

## 常见问题

| 现象 | 排查方法 |
| --- | --- |
| 页面打不开 | 用 `docker compose --profile full ps` 检查前后端。端口占用时调整 `WEB_PORT`、`BACKEND_PORT`。 |
| 上传失败或一直在解析 | 检查 SeaweedFS 凭据和 RabbitMQ 状态，再查看 `docker compose --profile full logs --tail 100 backend`。 |
| 已显示 READY，但查不到原文 | 先核对已读位置和版本。READY 可能只有词法索引，再检查[索引状态](trgm.md)和嵌入服务。 |
| 生成中途断开 | 先[查询请求状态](agent-lifecycle.md)，不要直接重新生成或重复保存。 |

## 开发与复现

[架构设计](architecture.md) · [接口清单](reference.md) · [工程回归](part6/delivery.md) · [评测结果](../eval/results/FINAL-SUMMARY.md)

<details>
<summary>本地开发：环境、PowerShell、Linux 与 macOS</summary>

## Requirements

- JDK 21 (set `JAVA_HOME` to the JDK).
- Node.js 24 and npm for the frontend. Use a separate development environment, not a running production stack.
- Docker with Linux containers running.
- RabbitMQ is included in Docker Compose; its management console is available at `http://localhost:15672`.
- Maven is provided by `backend/mvnw` and `backend/mvnw.cmd`.

## Run Locally (PowerShell)

From the repository root:

```powershell
docker compose up -d --wait
$key = New-Object byte[] 32
[Security.Cryptography.RandomNumberGenerator]::Create().GetBytes($key)
$env:JWT_SECRET = [Convert]::ToBase64String($key)
$env:OPENAI_API_KEY = "<your-api-key>"
$env:OPENAI_BASE_URL = "https://api.openai.com"
$env:CHAT_MODEL = "gpt-4o-mini"
$env:EMBEDDING_MODEL = "text-embedding-3-small"
$env:CHAT_STREAM_TIMEOUT_MS = "90000"
cd backend
.\mvnw.cmd spring-boot:run
```

## Run Locally (Linux / macOS)

From the repository root:

```bash
docker compose up -d --wait
export JWT_SECRET="$(openssl rand -base64 32)"
export OPENAI_API_KEY="<your-api-key>"
export OPENAI_BASE_URL="https://api.openai.com"
export CHAT_MODEL="gpt-4o-mini"
export EMBEDDING_MODEL="text-embedding-3-small"
(cd backend && ./mvnw spring-boot:run)
```

In another terminal, start the web app at `http://localhost:5173` (Vite proxies `/api` to port 8080):

```bash
cd frontend
npm ci
npm run dev
```

The server listens at `http://localhost:8080`. Flyway applies the migrations in `backend/src/main/resources/db/migration` on startup.
The default Actuator web exposure is `health` only. Graceful shutdown uses `SHUTDOWN_PHASE_TIMEOUT`
(90s per phase). Hikari defaults per instance: `HIKARI_MAX_POOL_SIZE=20`, `HIKARI_MIN_IDLE=2`,
`HIKARI_CONNECTION_TIMEOUT_MS=5000`, `HIKARI_LEAK_DETECTION_MS=60000`. Check total database capacity
across all instances before scaling. These settings are not measured throughput.

Keep the same secret across restarts to preserve token validity. Never commit a real secret.
`JWT_SECRET` is a Base64-encoded random key of at least 32 bytes; `JWT_EXPIRATION` is in seconds (default: 3600).
The visible desktop client checks for renewal every 30 seconds after recent interaction (within 10 minutes).
Renewal requires a still-valid login and does not extend the original session beyond eight hours
(or the configured token lifetime when longer). It does not replay interrupted writes or AI requests.
After expiry, signing in as the same reader within the running app returns to the interrupted route.

</details>

<details>
<summary>模型、嵌入服务、网关与存储配置</summary>

## Models

An authenticated reader can override the server chat model in **个人设置 → AI 模型**
with a personal DeepSeek API key. Chat uses the official DeepSeek endpoint; embeddings
continue using the server's embedding configuration. Removing the key restores system chat.
New personal keys require `BYOK_ENCRYPTION_KEY`, an independently generated, Base64-encoded
32-byte key, **not** `JWT_SECRET`. Without it system chat still works, but new personal keys cannot
be stored. V2 ciphertext is bound to the user ID. Before changing JWT secrets on an old installation,
follow the [migration and rotation procedure](part14-performance-security.md). Use HTTPS outside
localhost. Saving a key does not make a billable test call.

Chat and embeddings use OpenAI-compatible APIs and can come from different providers.

| Variable | Default | Purpose |
| --- | --- | --- |
| `OPENAI_API_KEY`, `OPENAI_BASE_URL`, `CHAT_MODEL` | OpenAI, `gpt-4o-mini` | Chat model |
| `EMBEDDING_BASE_URL`, `EMBEDDING_API_KEY` | the chat endpoint and key | Embedding endpoint, if different |
| `EMBEDDING_MODEL` | `text-embedding-3-small` | Embedding model; books are indexed per model |
| `EMBEDDING_QUERY_INSTRUCTION` | empty | Prefix for search queries, for models trained with one (BGE) |
| `EMBEDDING_ZERO_PAD` | `false` | Zero-pad vectors shorter than the 1536-dimension column (cosine similarity is unchanged) |

### Local embeddings (e.g. chat on DeepSeek)

DeepSeek has no embedding API. Run a local embedding model with the `local-models` Compose profile
([text-embeddings-inference](https://github.com/huggingface/text-embeddings-inference), CPU):

```bash
docker compose --profile local-models up -d embeddings   # BAAI/bge-base-zh-v1.5 on 127.0.0.1:8081
export OPENAI_API_KEY='<deepseek-key>' OPENAI_BASE_URL=https://api.deepseek.com CHAT_MODEL=deepseek-chat
export EMBEDDING_BASE_URL=http://127.0.0.1:8081 EMBEDDING_API_KEY=local
export EMBEDDING_MODEL=BAAI/bge-base-zh-v1.5 EMBEDDING_ZERO_PAD=true
export EMBEDDING_QUERY_INSTRUCTION='为这个句子生成表示以用于检索相关文章：'
```

Inside the `full` Compose profile, use `EMBEDDING_BASE_URL=http://embeddings`. On two CPU cores the model
embeds about one 500-character passage every two seconds, so a 100,000-character book takes about eight minutes to index.

### AI Gateway (Tiered Routing, Usage Ledger & Budgets)

**成本口径。** 预算授权、保守预留、实际用量和账本估价分开。匹配 O200K 的纯文本 GPT-4o / GPT-4.1 请求按本地分词数加消息封装余量预留，JS 可选本地 `tiktoken@1.0.22`。DeepSeek 文本请求按消息 UTF-8 字节加每请求 128、每消息 32 的余量和完整输出上限预留，不重复计算固定 JSON 与思考控制字段。工具、未知模型或模板仍走保守上界。中英文估算仅作校准，不能据此放宽预算。不得把预留/账本比当成扣费倍数。

**模型能力与费率。** `ai.gateway.capabilities` 支持按模型及 `"[provider/model]"` 覆盖 `json-object`、`disable-thinking`，每次后备路由独立解析。仅结构化请求使用，默认兼容 [JSON 输出](https://api-docs.deepseek.com/guides/json_mode/) 及[思考模式](https://api-docs.deepseek.com/guides/thinking_mode/)，未知模型默认不附加。使用 `ai.gateway.pricing` 覆盖部署费率。新记录对 Flash / V4 Pro 按[官方未缓存峰值价格](https://api-docs.deepseek.com/quick_start/pricing/)保守核算，每百万输入/输出 token 分别 0.30/1.20 和 1.32/3.96 美元。未扣除缓存或低谷折扣，不代表发票，历史成本不按新价改写。

**资源隔离。** 默认 Hikari 上限 20、最小空闲 2、取连接超时 5 秒、泄漏告警 60 秒。Agent 入口默认同时处理 64 个请求，另有 192 个排队名额；分别用 `readingagent.stream.concurrency` 与 `readingagent.stream.queue-capacity` 调整。排队先于共享限流查库。队列拒绝和单用户限流均可能通过 SSE 的 429 返回；前者不创建对话。登录限流按节点生效，多个实例部署仍要在入口统一限流。

The chat gateway and embedding client record calls in `ai_usage_events`. Provider usage, estimates
and unknown usage are distinct. A partial failed stream may have incurred costs. Check individual
events as well as **个人设置 → AI 用量与预算** and reply footers. With budgets enabled, each provider
attempt reserves capacity in PostgreSQL before dispatch. The budget view includes unresolved holds;
the usage ledger reports observations, not those holds. See [Part 13: concurrency and recovery](part13-reliability.md).

| Variable | Default | Purpose |
| --- | --- | --- |
| `AI_GATEWAY_ROUTING_ENABLED` | `false` | Enable `taskKind:phase > phase > default` multi-provider routing and fallback chains |
| `AI_GATEWAY_BUDGET_ENABLED` | `false` | Check per-run, daily and monthly limits (429; after stream opening this can be an SSE error) |
| `AI_GATEWAY_PLATFORM_DAILY_TOKEN_LIMIT`, `AI_GATEWAY_PLATFORM_DAILY_COST_USD_LIMIT` | `0`, `0` | Optional shared daily pool for non-BYOK attempts; zero disables the respective limit |
| `AI_RATE_LIMIT_SHARED` | `false` | PostgreSQL sliding window and concurrent stream leases instead of per-process counters |
| `AI_GATEWAY_DAILY_TOKEN_LIMIT`, `AI_GATEWAY_DAILY_COST_USD_LIMIT` | `200000`, `2.00` | Per-user daily soft/hard budget limits |
| `AI_GATEWAY_MONTHLY_COST_USD_LIMIT` | `20.00` | Per-user monthly USD cap |
| `AI_GATEWAY_PER_RUN_TOKEN_LIMIT`, `AI_GATEWAY_PER_RUN_COST_USD_LIMIT` | `30000`, `0.25` | Single-run token and USD guardrails |
| `READING_AGENT_EXPLAIN_SELECTION`, `READING_AGENT_ENTITY_RECALL`, `READING_AGENT_CROSS_BOOK_COMPARE`, `READING_AGENT_DIRECT_STATS` | `true`, `false`, `false`, `true` | Independent task-route flags for guided selection, entity recall, two-book comparison, and zero-LLM reading-stats answers |

With `READING_AGENT_ENTITY_RECALL=true`, a guarded single-book selection (button or free question) and
short, explicit name questions in READ_SO_FAR share a two-lookup limit. The server checks the proposed
name, role and quote against visible text and renders the source directly. SSE `context.entityOutcome`
distinguishes EXACT, CANDIDATE, MENTION, CLARIFY, NO_POSITION, EMPTY and UNAVAILABLE. A similar name is
never presented as a confirmed alias. Mixed questions and relationship requests use general tools.
When no visible history exists, a direct question about a previous conversation can return
`HISTORY_UNAVAILABLE` without calling a model; reading progress is not conversation history.

With `READING_AGENT_DIRECT_STATS=true`, plain library questions about duration, sessions, active days or distinct
books use the reader's local dates. Rolling 7/30-day windows include today; calendar weeks start on Monday.
These answers skip chat, auto-title and memory jobs. Unsupported units and mixed questions use the regular route.

With `READING_AGENT_CROSS_BOOK_COMPARE=true`, duplicate titles prompt for an edition (up to five per title).
Reply with an ordinal or unique author, or select a button. Buttons send the previous request UUID in `replyTo`.
Only the next message in the same library context can continue within 15 minutes. The server rechecks both
edition lists before retrieval. A new question, cancellation or changed edition invalidates the old selection.

Migration V34 stores the foreground `usage` snapshot on completed replies and restores older snapshots when
the ledger has matching events. Expand a reply footer to query current foreground and background costs separately.
Missing costs are unknown, not zero.

Example tiered routing profile (via Spring `application-local.yml` or environment properties):

```yaml
ai:
  gateway:
    routing:
      enabled: true
      providers:
        deepseek:
          base-url: https://api.deepseek.com
          api-key: ${DEEPSEEK_API_KEY}
      routes:
        TITLE:  { primary: deepseek/deepseek-flash, fallbacks: [system/gpt-4o-mini] }
        MEMORY: { primary: deepseek/deepseek-flash, fallbacks: [system/gpt-4o-mini] }
        DIGEST: { primary: deepseek/deepseek-flash, fallbacks: [system/gpt-4o-mini] }
        REWRITE: { primary: deepseek/deepseek-flash, fallbacks: [system/gpt-4o-mini] }
        ASSESS: { primary: deepseek/deepseek-v4-pro, fallbacks: [system/gpt-4o-mini] }
        ANSWER: { primary: deepseek/deepseek-v4-pro, fallbacks: [system/gpt-4o-mini] }
```

Personal BYOK DeepSeek keys never silently fall back across providers and are exempt from platform cost budgets by default.

## Object Storage

SeaweedFS provides the local S3 API at `http://localhost:8333` and persists data in the `seaweedfs_data` volume.
The port is bound to loopback only. Its development credentials are in `infra/seaweedfs/s3.json` and are not suitable for production.
Override `S3_ENDPOINT`, `S3_ACCESS_KEY`, `S3_SECRET_KEY`, `S3_BUCKET`, `S3_REGION`, `S3_PATH_STYLE_ACCESS` and
`S3_PRESIGNED_URL_TTL` for other environments. If credentials change, update both the SeaweedFS JSON identity and the Spring environment.

The `read-in-books` bucket is created lazily on the first upload. The backend accesses storage only through
`FileStorageService`; SeaweedFS-specific details stay inside `S3StorageService`.

RabbitMQ provides durable parse and dead-letter queues for asynchronous book indexing. Local management credentials
default to `read_in_rabbit` / `local_dev_only` and must be overridden outside local development.

## Web Search MCP

The optional `mcp-websearch` sidecar runs [Open WebSearch](https://github.com/Aas-ee/open-web-search) in HTTP
mode. In the `full` profile the backend reaches it at `http://mcp-websearch:3000`; on the host it is exposed at
`http://127.0.0.1:3010`. The host allowlist is loopback or `mcp-websearch`; endpoints are relative paths.

Web tools are bound only when the reader enables **联网查背景** (`allowExternalKnowledge=true`). The agent never
uses web search as a substitute for book evidence; web results are reported as online sources in the answer basis.
An optional Tavily key (`TAVILY_API_KEY`) enables the companion Tavily tool using a bearer header at
`https://mcp.tavily.com`, with redirects disabled. Missing sidecars or keys degrade
cleanly and never block application startup.

</details>

<details>
<summary>测试与离线复现</summary>

## Tests

See [isolated k6 and PostgreSQL measurements](../eval/results/part14-load-v1.md) for the deterministic
stream, queue, cache and filtered vector benchmarks. They do not use paid model traffic.

Retrieval quality is measured separately from the test suite; see [`eval/README.md`](../eval/README.md).
Set `RETRIEVAL_PASSAGE_BIGRAMS=true` to expand long Chinese passage queries on PGroonga **only
for lexical-only retrieval and lexical fallback**. This does not change vector fusion, personal note
searches or first-mention lookups and needs no reindex. The repository default is off.
For the 30-case reading agent replay, offline HTTP smoke test and opt-in live Chat comparisons, see
[`eval/agent/README.md`](../eval/agent/README.md). Only explicitly authorized live runs contact a model provider.

With Docker running, first configure the [local mock endpoints](part6/delivery.md) in a clean shell. Then execute from `backend`:

```powershell
.\mvnw.cmd test   # Windows
./mvnw test        # Linux / macOS
```

From `frontend` (PowerShell; Windows defaults to Edge, Linux uses Playwright Chromium):

```powershell
npm ci
npm test
node --test ../eval/agent/report.test.mjs
npm run build
$env:E2E_PORT = "15316"
npm run test:e2e -- e2e/stream-contract.spec.ts
```

Omit the spec path for the full browser suite. [GitHub Actions](../.github/workflows/ci.yml) runs
the Maven suite, frontend unit and report tests, type check, build and mocked Playwright suite
on pull requests and pushes to main.

The tests use `@SpringBootTest`, MockMvc and disposable PostgreSQL and SeaweedFS Testcontainers, not local services.
The test JWT key is generated in memory. No `JWT_SECRET` or running Compose database is required for tests.
Transactional tests roll back automatically; the concurrent-registration test explicitly cleans its user.
Coverage includes registration, BCrypt, duplicate/concurrent usernames, login, JWT validation, current-user isolation,
EPUB structure validation, SHA-256 deduplication and upload rollback cleanup.
Use mock endpoints for tests, not personal credentials. Some legacy flows can still attempt
embedding lookup even with a mocked answer generator; see [isolated test setup](part6/delivery.md).
Chat tests cover scoped retrieval, prompt-injection data fencing, invalid citation removal, empty retrieval,
request idempotency, cross-user denial, model exceptions, stream timeouts and client-disconnect cancellation.
The book integration suite also exercises the complete upload, listing, status, download URL and deletion lifecycle
for two users, including duplicate-content rules and cross-user authorization failures.

</details>

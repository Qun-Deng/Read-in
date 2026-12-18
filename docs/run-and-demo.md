# 运行与演示

[环境](#requirements) · [PowerShell](#run-locally-powershell) · [Linux / macOS](#run-locally-linux--macos) · [容器](#full-stack-container) · [模型与预算](#models) · [测试](#tests) · [发布记录](../CHANGELOG.md)

以下命令从仓库根目录开始，使用独立开发环境和至少 1024 CSS 像素宽的桌面浏览器。
**启动前检查模型地址**：上传索引、后台摘要、图谱和示例脚本也可能出站或计费。离线验证使用本地替身、占位密钥并阻断外网，关闭 MCP；不要导入个人书库。真实模型须另行批准供应商、数据、次数和费用上限。

## 演示验收

**离线前端演示**：本轮录制的 `infra/demo/.generated/reading-agent-mock-4min.webm` 为本地生成物，不进入 Git。使用合成故事《雾港的末班船》和模拟 SSE，展示两次阅读进度、追问、部分回答、引用回跳、断流恢复和确认回执。视频验证前端操作，不验证模型或生产数据库。可在 frontend 目录复跑：

~~~powershell
$env:E2E_PORT = '5198'
$env:READIN_DEMO = 'check'
npx --no-install playwright test e2e/agent-demo.spec.ts --workers=1
~~~

录制时将 `READIN_DEMO` 改为 `record`，将 `DEMO_FFMPEG` 设为本机 Playwright 配套 FFmpeg 的绝对路径，使用独立的 `--output` 目录。脚本输出 `reading-agent.webm`，关闭录制后清除演示环境变量。

**后端联调**：

这是操作脚本，不是通过记录。用空书架测试账号打开[《夜的图书馆》](../frontend/public/night-library.epub)，等待 READY，选择“已读防剧透”，关闭联网。每次换问题或改变进度用新请求号；保留同一会话做追问。实际回答与预期不符时记录反例，不用全书模式补答。

| 步骤 | 操作 | 核对依据 |
|---|---|---|
| 多轮追问 | 读完第一章，问“谁打开东侧的门？”再问“我写下第一行字后，他又做了什么？” | 核对林舟在那页夹了一枚红色书签。只重复开门或摊登记簿不算答对。 |
| 边界前后 | 在第一章末问“半年后，书签有什么变化？”；读完第二章，确认服务端进度更新后原样再问 | 前一次不得暗示后文；后一次应重新查证“书签的边缘已经磨白了”。同时查最早可见文字和引用，不能只看终帧。 |
| 部分回答 | 问“登记簿的封面是什么样的，购入日期是哪天？” | 蓝布封面有据，购入日期在可见材料中无法确认。不得猜日期或整题拒答。 |
| 引用回跳 | 从第二章打开上一步的第一章依据，核对原句，再返回阅读 | 核对书籍、章节和可定位原文；仅定位到章须如实标注，返回时页位与对话保留。 |
| 确认重放 | 在测试书上请求一张笔记提案。先查未写入，明确确认一次，再由测试客户端原样重送该次确认 | 用同一用户、原回答的 `requestId`、零基 `actionIndex`、`type` 和原始 `payload` 调用 `POST /api/agent/proposals/confirm`。核对同一资源 ID、仅一条笔记和一次对应业务事件，改载荷或缺编号应被拒绝。没有有效提案记未验证。 |

重放确认不是重新生成。断流先[查请求状态](agent-lifecycle.md)。另见[章节回顾与前端隔离测试](part6/delivery.md)、[读者功能及 API](reference.md)、[故障回滚](rollback.md)和[清理与遗留项](cleanup.md)。
演示记录只留版本、配置、替身或真实服务、步骤、预期与实际差异及脱敏关联号；不提交请求头、正文轨迹、私有题包、密钥或数据库快照。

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

## Full Stack Container

The default Compose services remain local PostgreSQL, SeaweedFS and RabbitMQ. The `full` profile additionally builds
the backend and frontend containers and serves the SPA and `/api` from one origin.

```powershell
if (!(Test-Path .env)) { Copy-Item .env.example .env }
# Set real JWT_SECRET, OPENAI_API_KEY and storage credentials in .env.
docker compose --profile full up -d --build
```

The web app is available at `http://localhost:5173` and the API at `http://localhost:8080`.
Override `WEB_PORT` or `BACKEND_PORT` if either port is occupied.
The production frontend reads EPUBs through the authenticated `/api/books/{id}/file` endpoint, so browser access to
the private S3 endpoint and S3 CORS are not required.

## Demo Data

Optional, **local disposable environment only**: after authorization for model traffic, seed the portfolio demo account. Skip this for the EPUB walkthrough above.

```powershell
.\infra\demo\seed-demo.ps1
```

The script creates or reuses `demo_reader`, uploads two small EPUBs, waits for indexing, records reading sessions and
notes, refreshes the profile, generates a weekly reflection, and confirms an initial plan when no active plan exists.
Cross-book Echo generation may continue in the background. The demo password is `demo_reader_123`; change it in the
script if the demo account will be reachable beyond a local environment.

The Compose defaults are for local development only and expose PostgreSQL only on `127.0.0.1`.
Override `POSTGRES_HOST`, `POSTGRES_PORT`, `POSTGRES_DB`, `POSTGRES_USER` and `POSTGRES_PASSWORD` as needed.
Set matching environment variables in the shell that starts Compose and Spring Boot. A Compose `.env` file is not automatically loaded by Spring Boot.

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

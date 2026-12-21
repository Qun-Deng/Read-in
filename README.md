# Read-in

面向桌面浏览器的 EPUB 阅读器，支持按阅读进度问答、检索个人笔记和跨书比较。

**[观看项目演示（7:12，MP4）](docs/media/Read-in-demo.mp4?raw=1)** · [技术实现](#技术实现) · [评测摘要](#评测摘要) · [快速启动](#快速启动)

实录使用《罗杰疑案》和《献给阿尔吉侬的花束》两本完整 EPUB。重点片段：`01:53` 防剧透对照、`03:57` 跨书问答、`06:08` MCP 联网查证。

## 从阅读到查证

- **防剧透**：读到第一章时，服务端按已读位置检索。切换「整本书」后，同一问题可以引用后续章节。
- **笔记检索**：六种划线颜色对应不同用途。比如红色表示存疑，助手可以找回当时的问题，而不把它当成读者认同的观点。
- **来源核对**：区分书内原文、读者笔记和联网资料。跨书比较可回查不同来源，联网工具需要用户授权。
- **写入确认**：助手起草札记或提出计划调整，读者确认后才写入。自动记忆可查看来源、停用或恢复。

## 技术实现

Java 21、Spring Boot、Spring AI、PostgreSQL、RabbitMQ、SeaweedFS；前端使用 Vue 3 和 TypeScript。

1. **入库**：原文件写入 SeaweedFS，RabbitMQ 分发解析任务。正文按章节切块，阅读位置与划线使用 EPUB CFI 定位。
2. **检索**：书内伴读与书架助手共用 `POST /api/agent/stream`。服务端校验书籍归属与阅读范围，再按任务调用原文、笔记、图谱或 MCP 工具。
3. **交付**：SSE 返回工具步骤、回答与引用。历史对话用于理解问题，不能代替原文。模型提案需要单独确认，重复确认返回原回执。

## 评测摘要

- **检索**：在同一组 40 道历史实验题上，Hit@5 从 65% 提升至 80%。其中需要多处证据的 6 题仅 2 题找齐依据，仍是主要难点。
- **回答**：32 道定向题按跨批次最新记录统计，全部完成，仍有 6 次引用门槛未通过。完成不代表答对。
- **并发**：使用模拟模型时，200 并发下完成 600/600 次请求，完整响应 P95 为 1.985 秒。该结果不代表远程模型延迟。

## 快速启动

在仓库根目录使用 Docker Compose。首次启动前，按 `.env.example` 创建 `.env`，替换密钥、数据库与存储凭据，配置对话和嵌入模型。S3 凭据须与 `infra/seaweedfs/s3.json` 中的身份一致。已有配置请勿覆盖。

```sh
docker compose --profile full up -d --build
docker compose --profile full ps
```

打开 `http://localhost:5173`，登录后导入 EPUB，等索引状态变为 `READY`，选择「已读防剧透」开始提问。导入时也可能调用远程模型，请先确认书籍使用权限和费用设置。

<details>
<summary>模型配置与本地测试</summary>

- 对话模型：设置 `OPENAI_BASE_URL`、`OPENAI_API_KEY`、`CHAT_MODEL`。只在本地配置真实密钥，不提交 `.env`。
- 嵌入服务：设置 `EMBEDDING_MODEL`。如需独立端点，另设 `EMBEDDING_BASE_URL` 和 `EMBEDDING_API_KEY`。
- 联网检索：不需要 MCP 时设置 `MCP_ENABLED=false`。关闭联网检索不会禁用远程模型。

| 任务路由 | 默认值（依次对应） |
| --- | --- |
| `READING_AGENT_EXPLAIN_SELECTION`, `READING_AGENT_ENTITY_RECALL`, `READING_AGENT_CROSS_BOOK_COMPARE`, `READING_AGENT_DIRECT_STATS` | `true`, `false`, `false`, `true` |

使用 Node.js 24 和 JDK 21。前端在 `frontend` 下执行 `npm ci`、`npm test`、`npm run build`。后端在隔离测试环境的 `backend` 下执行 `./mvnw test`（Windows 用 `mvnw.cmd`）。检索评测单独运行 `./mvnw test -Peval -Deval.embeddings=hash`，哈希模式用于离线验证，不代表真实嵌入质量。

</details>

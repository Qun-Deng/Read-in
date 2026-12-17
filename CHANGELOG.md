# Read-in 版本记录

## [v0.4.0](https://github.com/Qun-Deng/Read-in/compare/v0.3.0...v0.4.0) · 2026-12-17

### 升级前

- 从 v0.3.0 升级涉及 Flyway V39 至 V46。先备份数据库，按[多实例与恢复说明](docs/part13-reliability.md)核对各节点配置和在途请求。
- 使用个人模型密钥的部署需要独立的 `BYOK_ENCRYPTION_KEY`。迁移旧记录前保留原 JWT 密钥，按[迁移与轮换步骤](docs/part14-performance-security.md)操作。未配置独立密钥时不能新增或替换个人密钥。
- 使用自定义联网服务的部署需核对 MCP 主机和路径限制。EPUB 上传与解析现在共用路径、解压大小和压缩比限制。

### 主要变化

- 阅读与笔记：伴读支持中断恢复和重试；新增素材收藏、札记来源、记忆控制与划线意图，阅读回顾可折叠。
- 问答与检索：改进已读范围内的证据检索、追问和引文校验。实验策略未整体切换为默认，详见[评测结果与限制](eval/results/part12-live-v1.md)。
- 后端：新增模型调用预算预留、跨节点取消与共享限流、消息投递认领和恢复。合并并发缓存请求，优化向量查询，详见[本地压测](eval/results/part14-load-v1.md)。

## [v0.3.0](https://github.com/Qun-Deng/Read-in/compare/v0.2.0...v0.3.0)

桌面阅读工具与原文引用预览。

## [v0.2.0](https://github.com/Qun-Deng/Read-in/tree/v0.2.0)

阅读会话与进度恢复、阅读首页和内置示例书。

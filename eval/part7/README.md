# Part 7.1–7.3：离线评测准备

下一步：[Part 7.4 题集与判分规范](dataset/README.md) → [Part 7.5 自动执行、对照与报告](runner/README.md)。题集校验和旧输出初筛均不运行新书问答。

这是语料与初始状态，不是回答质量评测。只运行本目录命令；不启动 Spring 应用、RabbitMQ、模型或正式 Compose。准备环境不需要 API Key。实际运行使用 JDK 21、Node 24、前端锁文件安装的依赖、已缓存的 Maven Wrapper 与 Maven 依赖、Docker Compose，以及本机已有的 `readin-postgres:pg17-pgroonga` 和 `chrislusf/seaweedfs:4.56` 镜像。Maven 使用离线模式，Compose 禁止拉取镜像。

## 运行

在仓库根目录，使用有权处理的本地原书。不要把原书、映射、数据库备份或账号文件放入 Git。以下示例为 PowerShell：

```powershell
node eval/part7/manage.mjs prepare "$env:USERPROFILE/Downloads"
node eval/part7/manage.mjs init dev
node eval/part7/manage.mjs verify dev
node --test eval/part7/corpus.test.mjs eval/agent/report.test.mjs
```

- `prepare` 按字节数和完整 SHA-256 匹配，不依赖下载文件名。复制到用户私有目录后可省略路径，重新校验并生成映射。修改版、同名换版、目录漂移、无法回跳均阻止导入。
- `init dev` 建立独立 PostgreSQL、SeaweedFS 和三名用户，拒绝向已有用户的库追加。执行所有 Flyway 迁移、上传校验、真实 EPUB 解析、S3 写入与读回校验，直接写入词法切片，验证成功后自动创建数据库快照。
- `verify dev` 校验版本、哈希、账号密码约束、书籍归属、进度 CFI、每本书当前 spine 的可检索正文、切片和资料数量、零向量与空用量/发件箱。用于检查**初始状态**，不是业务运行后的评分。
- `snapshot dev --confirm-dev` 在验证通过后替换本地数据库快照；`restore dev --confirm-dev` 以单事务恢复快照，重放锁定的书籍对象并再次验证。执行前关闭连接到该库的业务进程。快照不是通用 S3 备份，不清除未被数据库引用的额外对象。
- `stop dev` 停止该组容器但保留卷；`verify dev` 可再次启动。只有 `clean dev --confirm-dev` 会移除该组容器、数据卷、卷内快照和对应凭据；保留原书和本地语料副本。
- 以上子命令均接在 `node eval/part7/manage.mjs` 之后。完整环境将 `dev` 和确认参数中的 `dev` 同时替换为 `full`。完整环境仅用于留出验证，不在该库调试题目。

## 版本与隔离

[manifest.json](manifest.json) 锁定八本原书的版本、字节、文件哈希和章节映射哈希。原始 EPUB 不改写；B08 的书名由清单提供，B04 兼容原 mimetype 的 CRLF。映射包含 spine、目录目标与片段、阅读位置、可回放划线。实际章节号、目录项和 spine 不是同一概念。B06 的正文与前置材料在同一个 HTML 中，按正文起始标题选择位置。

本地目录为 `%LOCALAPPDATA%/Read-in/readin-epub-v1`，非 Windows 默认 `~/.local/share/Read-in/readin-epub-v1`。原书副本和带引文的映射只在本地；每组随机生成的账号、数据库和 S3 凭据在各自子目录的 `access.json`，不要粘贴到日志。账号密码按登录 DTO 校验，库内仅保存 BCrypt。未启动评测 Web 服务，这些账号不在正式书架。

| 环境 | 项目 | PG / S3（仅回环） | 书籍 |
|---|---|---|---|
| dev | readin-eval-dev | 15437 / 18337 | B01–B06 |
| full | readin-eval-full | 15438 / 18338 | B01–B08，含盲测《三国演义》和《罗杰疑案》 |

两套数据库、卷、对象桶、凭据分离。开发库不导入留出书；完整库仅对留出书放置固定阅读进度，不预置其问答、笔记或记忆。共享的本地原书目录用于版本校验，不是进程权限层面的盲测沙箱。

## 初始状态

[readers.json](readers.json) 规定百分比目标与模拟偏好。按清单指定正文范围内符合条件的段落文本节点字符数定位至最近的覆盖节点末尾，使用 epub.js 生成并往返验证 CFI，不把百分比当作精确页码。标记时间距首次初始化 72 小时。每个历史会话含一问一答，文本为合成夹具，不是模型输出。批注是划线子集。

| 账号 | 书籍（开发 / 完整） | 划线 / 批注 | 札记 | 记忆 | 会话 |
|---|---:|---:|---:|---:|---:|
| eval_new | 0 / 0 | 0 / 0 | 0 | 0 | 0 |
| eval_reader | 6 / 8 | 100 / 40 | 15 | 20 | 10 |
| eval_other | 3 / 3 | 20 / 10 | 5 | 5 | 3 |

隔离对照共享 B01、B04、B05 的版本，使用不同进度、独立对象、私有标记和相反偏好。进度之前的划线引用经真实解析切片复核。固定语料不代表已完成出题。

## 评测边界

- 仅产生 `lexical-only` 索引，向量列为 NULL。未发送生成、嵌入或 Judge 请求，也没有将零调用解释成零成本质量成绩。
- 不经过正式上传队列，不生成摘要、关系、画像和模型记忆。此流程验证语料与账号，不代替真实 Web 上传、异步处理和语义质量评测。
- 沿用[分层评分设计](../agent/evaluation-plan.md)与[历史回归资产](../results/README.md)。后续把三个账号、原书 ID、版本、阅读 CFI、允许和禁止证据绑定到题目。旧回放不能充当真实回答；硬失败不可被 Judge 推翻。

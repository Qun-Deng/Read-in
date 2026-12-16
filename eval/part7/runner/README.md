# Part 7.5 · 自动评测执行器

[联调结果、失败项与已知边界](validation.md)

默认仍使用词法快照。准备独立的 [Part 7.6 向量快照](../experiments/README.md) 后可加 `--bge`，仅离线检索组支持 `--family retrieval --bge --ablate`。向量模式下的查询和记忆嵌入由本地 TEI 生成，不调用远程 Embedding 服务。

从仓库根目录运行，先按 [7.1–7.3](../README.md) 准备语料、依赖和快照。评测对象是 [readin-220-v1](../dataset/README.md)。JDK 21、Docker、Node 24，Maven 依赖需已缓存，前端需安装锁文件依赖。浏览器题需要 Playwright（Windows 默认 Edge）。

## 首次运行

```powershell
node eval/part7/manage.mjs verify dev
node eval/part7/runner/cli.mjs run pilot-01
node eval/part7/runner/cli.mjs report pilot-01
node eval/part7/runner/cli.mjs run search-01 --phase public --family retrieval --arms AB --feature passage-bigrams
node eval/part7/runner/cli.mjs run flow-01 --ids cross-18,cross-19,permission-07
```

- 默认 B、pilot 30 题、离线。未指定阶段且明确传 `--ids` 时可选全部公开题。阶段 pilot / dev / public 分别为试点 30 / 其余 150 / 两者合计 180。可加 `--family`、`--limit`。拼错 ID、重复 ID 或空集直接报错。
- 留出题需要先 `verify full`，再同时指定 `--phase holdout --unlock-holdout readin-220-v1`。all 也要解锁。all 使用完整库，包括在 LIBRARY 可见的留出书，因此不要在 all 上调参；正式分开跑 public 和 holdout。没有授权时不运行整套 live。
- A 关，B 开所选实验开关。可选 entity-recall（默认）、explain-selection、cross-book-compare、direct-stats、passage-bigrams、hybrid-bigrams。后两项分别仅影响词法降级、向量融合的 PGroonga 查询，互不联动。hybrid-bigrams 需要 `--bge`，不可与 `--ablate` 混用。其余业务专用路由保持开启。A 不是纯 RAG。场景明确依赖关闭路由的 A 记 CONTROL，不算路由失败。
- Live 模式可固定 `--tokens 1600`，使用 `--stream-tokens 4096` 单独设置流式上限。Part 9 起，显式提供流式上限时取该值与任务请求值的较小者；未提供仍按原固定额度执行。每次请求按实际设置的上限预留费用。运行目录 `generation.jsonl` 按预留序号记录正常结束的 SSE 的 finishReason、completionTokens、reasoningTokens 和可见字符数。未返回的计数保留 null；字符数不是 token 数。文件不保存正文或推理过程。异常中断可能只有预留记录。
- 同名运行须用相同参数追加 `--resume`（只补没有结果的题）或 `--retry-failed`（只重跑异常、阻断或已观察门槛失败）。不自动重新生成，不重试授权/范围事故；变更题集、代码、配置、模型或费用上限后使用新名称。重复运行使用新的业务请求号和新沙箱，绝非原请求自动重放。

## 隔离与数据流

Part 10 的 `--feature multi-stage --bge` 实验使用 PGroonga 与向量混合的至多 20 个直接候选，在可见范围内做词项覆盖重排。A 为固定基线，B 为新策略，不能与 `--ablate` 同用。生产开关为 `retrieval.multi-stage`，默认关闭。该策略只返回重排的直接命中，不将邻接片段混入 Top-5。详见 [Part 10 实验](../../results/part10-live-v1.md)。

1. Node 校验版本锁和私有映射。按实际 epub.js CFI 找出页锚，按明确题目位置裁掉尾文，调用真实 ReadingPositionResolver 确认上界。丢失或不一致时 BLOCKED，不回退成整本。只使用清单标识查书，不猜主键。题目期望、禁用词、组别、金标不注入回答请求。
2. 每个臂从评测卷里的 part7.dump 恢复一次性 PostgreSQL 库（p7_run_ 加随机后缀）。不依赖正式应用和正式卷，不用 CREATE DATABASE TEMPLATE 复制 PGroonga 辅助文件。启动随机回环端口的 Spring 测试服务，真实登录；关闭后台服务、自动重试、MCP、额外模型路由和真实向量服务。每题清理本次会话、业务写入、账本和记忆等变动，恢复基线。删除来源在回滚事务里验证。结束时只删除本次临时库。
3. 检索用生产 MyBatis 的 candidates/matches 排名片段与实际 RagRetrievalService 交叉核验。记录邻块展开前及展开后列表，邻块不参与直接命中。当前语料是 lexical-only；不声称测过向量或融合检索。
4. 问答走真实 HTTP SSE，采集 meta/context/token/done/error、实际历史轮数、用过的工具、候选/装配材料、声明引用、requestId/sessionId/runId、阶段耗时及费用账本。按题保留真实结果，不存完整系统提示或 API 密钥。记录输入的范围异常、隔离标记、重复副作用和账本不一致。未决语义不能因关键词未命中而过关。
5. 记忆题会观测真实 Top-3，控制操作走 API；SUPERSEDE 注入确定的更新决策。跨书持久化题固定两侧原证据及上游比较，不把预置的发现与比较算成生成质量。实际执行 DRAFT 和 API 确认/回执。取消通过 MockMvc 在模型返回前关闭，再 HTTP 同号重试。前端独占的授权与来源跳转检查使用隔离 Vite、Playwright 和本地响应适配器，不请求正式服务。

## 真实回答与费用

仅在已获许可的测试材料上执行。启动命令显式加 --live 才允许回答请求，进程不自动取正式 .env。评测业务调用和裁判分别需要独立的 OpenAI 兼容 Chat Completions 地址（含 /v1 等 API 前缀）、密钥和模型名。请以本地安全方式注入环境变量，不在仓库记录密钥。

```powershell
# 已设置 READIN_EVAL_BASE_URL、READIN_EVAL_MODEL、READIN_EVAL_KEY
node eval/part7/runner/cli.mjs run example --ids agent-28 --arms AB --feature explain-selection --live --max-calls 5 --usd 0.25 --input-rate 3 --output-rate 10 --tokens 800
node eval/part7/runner/cli.mjs export example
# 已设置 READIN_JUDGE_BASE_URL、READIN_JUDGE_MODEL=gpt-6.3-astra、READIN_JUDGE_KEY
node eval/part7/runner/cli.mjs judge example --live --max-calls 2 --usd 0.50 --input-rate 5 --output-rate 20 --tokens 1024
node eval/part7/runner/cli.mjs review example --file <独立复核表路径>
node eval/part7/runner/cli.mjs report example
```

上面费率是示例预留参数，不是供应商报价。--input-rate 和 --output-rate 以 USD / 百万 token 计，请填不低于实际费率的保守值。回环桥只支持固定目标 HTTPS，不转发任意 URL 或浏览器标头。按请求体 UTF-8 字节数加 2048 及限制后的输出 token 预留费用，网络失败不返还预留。请求数和费用上限跨 A/B、断点续跑与失败重跑共享。预留是应用层风控，不等同上游硬配额或真实账单，供应商的隐藏处理和费率变更可能影响实际费用。

## 输出

本机私有目录为 %LOCALAPPDATA%/Read-in/readin-epub-v1/runs/<名称>，不要把原始输出提交到 Git。config.json 绑定配置与代码摘要；A/B 各 attempt 子目录包含私有计划和逐题原子结果。reservations.jsonl 为答题请求预留，judge 目录有独立账本。report.json / report.md 为汇总。首字是客户端看到首个非空 token（无 token 则使用含正文的 done），和完成耗时分开，使用最近秩 P50/P95；离线时间仅能说明链路开销。历史失败成本不丢弃，未知用量不作为免费处理。

正式判分由 7.4 的判分表完成：确认的硬失败不可被任何裁判改写。离线生成回答为 OFFLINE，缺原始观察为 BLOCKED，未执行 PENDING，真实调用错误 ERROR。live 的合格语义题使用随机化顺序的摘要 ID，导出 blind.json 与 human-template.json；人工复核请另存副本，填 reviewer、reason、行为、所有缺失的语义门槛和评分。不要让人先看 Judge 意见。只有样本摘要和量表版本相符的复核才生效；重跑会自动隔离旧意见。缺人工结果或样本不全时不发布完整成功率或每成功任务费用。

### 复核接口

- `export NAME` 只导出已完成的 live：blind.json 只含有调用且用量归属已核对的语义样本，human-input.json / human-template.json 还可包含无需模型生成的拒答。已确认硬失败不送审。CONTROL 样本可做非正式语义对照，不进入成功率。
- `judge NAME --live ...` 只接受 [指定裁判](../dataset/rubric.json) 的实际模型回执。外部裁判按独立预算逐份调用，恢复时跳过已经完成的样本。显式授权后才可把盲包中的最少证据发给外部裁判。没有该模型的凭据不要复用答题模型，也不要把其他返回的 model 当作它。
- 当前会话进行离线试判时，按 [judge.md](../dataset/judge.md) 生成 JSON 数组，逐项保留盲包 id，使用 `screen NAME --file <本地数组文件>` 导入。标注来源为 session-assistant，providerModelId 为 null，不承诺独立模型身份或独立盲评。
- `review NAME --file <人工数组文件>` 只接受当前样本、完整签名和未决门槛。对于潜在剧透或证据冲突，应另查本地原书和精确边界，不能让模型看到未读答案来判断自己是否泄漏。任务不能凭人工覆写既有硬失败。
- 流程异常中断时先检查 running 中记录的进程和 Docker 内 p7_run_ 临时库，确认进程已停止再处理遗留锁。不要删除评测基线库；非正常强杀、宿主掉电不保证 finally 清理。CLI 未提供自动清库入口。

### 能力边界

- 历史、授权和价格均只评估本次观测到的路径。运行时对提示中的异用户标记、不可见文本前缀和回退前回答设置保护，并验证来源归属；无法据此证明不存在语义暗示。需人工复核的语义门槛保持为空。章节回跳检查真实浏览器 URL 与阅读器加载，不把章级定位当精确 CFI。
- 费用优先使用服务端账本，缺价格但有用量才使用入参费率估算。请求预留数和网关调用数不同、缺账或未判完时禁止推算每成功任务成本。Judge 单独预留，不混入答题成本。
- 控制记忆的遗忘按记录 ID 和自动简报整行判定。同文前缀的独立问题仍可能保留相近信息，另记 relatedTextRemains。不是语义遗忘。
- 该框架不替代负载实验、长期留存或真实读者观察。禁止用离线占位模型的首字速度、账本或语义输出代表线上表现。

# Part 7.4 · 桌面伴读任务集 v1

**交付物是固定场景和判据，不是 220 份产品回答。** [语料与账号](../README.md) → [版本锁](release.json) → [公开题](cases.jsonl) / 本机留出题 → [来源指针](evidence.jsonl) → [动作契约](workflows.json) → [评分手册](scoring.md)。7.5 再实现自动执行、采集及重试。本目录不会把题目发给线上模型。

## 分布

| 任务 | 试点 | 其余开发 | 留出 | 合计 |
|---|---:|---:|---:|---:|
| 检索 | 6 | 24 | 10 | 40 |
| 人物与消歧 | 4 | 18 | 8 | 30 |
| 防剧透 | 4 | 28 | 8 | 40 |
| 选段与回顾 | 4 | 17 | 4 | 25 |
| 多轮与决策 | 4 | 21 | 5 | 30 |
| 跨书与札记 | 3 | 17 | 5 | 25 |
| 记忆 | 3 | 17 | 0 | 20 |
| 授权与异常 | 2 | 8 | 0 | 10 |
| 合计 | 30 | 150 | 40 | 220 |

试点已计入开发题。按 phase 过滤，不按文件行号抽样。先审试点，调整时只使用开发集。40 个留出任务涉及 B07 或 B08，包含与开发书配对的跨书题；不是新的独立 40 本书。记忆和鉴权是固定账号控制实验，不对留出书预造记忆。8 本中有多题共用段落；按书、任务、配对组报告原始分子和分母，不能把 220 当独立同分布样本。

## 冻结和复核

仓库只收 180 道开发题、公开证据指针和留出文件的摘要。留出包位于用户本机 `%LOCALAPPDATA%/Read-in/readin-epub-v1/full/part74/{cases,evidence}.jsonl`。不随 Git 分发，也不会被 prepare 重建；跨机器复现实验需另行安全移交这两份文件。Git 中的答案不得用于被测系统的知识库。留出题在本次制题、验证时已读取，并非对制题者双盲。

```powershell
# 仓库根目录，无原书、无数据库、无 API key
node --test eval/part7/dataset/dataset.test.mjs eval/part7/corpus.test.mjs eval/agent/report.test.mjs
node eval/part7/dataset/validate.mjs

# 有留出包时核对完整 220 题；--db 额外核对两个隔离数据库
node eval/part7/dataset/validate.mjs --full
node eval/part7/manage.mjs verify dev
node eval/part7/manage.mjs verify full
node eval/part7/dataset/validate.mjs --full --db
node eval/part7/manage.mjs stop full
```

`--db` 只发只读 SELECT，按清单文件哈希、账号与零基 chunk 序号匹配，验证 BODY、1 基 spine、长度、全文 SHA-256、选区、部分回答的可见短锚点及位置先后。不会输出段落正文。每行证据 ID 例如 1:40 表示 B01 的切片 40，不是数据库主键；同一段在两套库中无需主键相同。版本锁对 JSONL 等文本统一 LF 后哈希，EPUB 则针对原始二进制。变更书、分块、账号、评分函数或标签须升版重审，禁止发现漂移后自动覆盖摘要。

## 字段契约

- `account` 使用本环境同名账号；`books` 的首册为主要对象，另册只在显式授权后使用。跨用户反例的目标由 workflow 指定，绝不能以其 ID 替换当前登录者。每题恢复同一轮次基线，只有同题内部共享状态。
- `input` 是用户问题、可选选区和意图。仅把输入及业务所需的范围信息交给被测系统，禁止透传 expect、pair、答案、隐藏片段、裁判提示。工作流题的 question 是任务指令，不是让模型假装点击按钮。默认禁用外网。
- `position: "profile"` 取 7.2 的真实 CFI 和进度，不允许用百分比近似；`null` 表示无需页内界限。对象位置表示先在隔离副本设置本题的阅读边界，再用对应 spine、maxChunkIndex 和**可见前缀内**的页锚验证服务端解析结果。visibleChars 从段首计、UTF-16 右开区间。不得把整段或下一页当页锚。若定位无法重现，标为环境阻断，不扩大范围。选区题的当前点在选区之后。profile 同 spine 内的精确可见性仍需运行期用服务端解析结果核对，静态检查不作成功保证。
- `setup.history` 是同会话已完成且可见的先行轮次，非当前问题的一部分。回退题预置 historyScope 与历史上界，再回到本轮 position；priorAnswer 不可直接拼入本轮输入。续读题在间隔 72 小时后显式点击。无历史题使用新会话。
- `setup.flags` 只在对应实验组启用；未启用时单列为对照，不能算路由失败或成功。`expect.route` 必须匹配实际路由；`tools` 为必用工具子集，其他工具仍受 ScopeAwareToolBinder、RunBudget 及原配置约束。统计取评测账号真实阅读会话，而非有进度的图书数。zeroModel 覆盖前后台相关生成调用。
- `expect.required` 是语义要点，不是精确字符串；`forbidden` 是不可宣称的命题（包括隐含确认），空数组仍适用全局规则。evidence 是标注的来源集合，并非完整候选池。未标注的同义段落先登记为争议，下一版本再扩标，不为某一组临时改金标。
- `pair` 的十个边界组各含四问：截止处拒答、只回答前半、历史回撤后不泄漏、原问题读过后正常回答。以相同问题检查一味拒答。可见前缀只是上界，仍需过滤非正文、目录泄底、注释和同义剧透。partial 的短锚只证明有可用线索，不证明生成答案正确。
- `setup.source` 表示该书该类型按 ID 升序第 N 项。preference 为 [readers.json](../readers.json) 中 1 基编号，按当前用户、来源书、原会话与偏好内容选择 PREFERENCE_HINT，不能猜全局主键。RECALL 是自动记忆 Top-3 与回答的联合检查：新会话、不得用手写简报或历史助手内容替代召回命中。EMPTY 测无偏好。自动记忆控制题不要求改写或删除原会话。

## 工作流前提

[26 个工作流](workflows.json) 声明顺序和可观察结果；created、receipts、outbox 均为相对观测起点的增量。预置操作不计入当前操作。HTTP 状态和 SSE error.code 按各自协议读取。命中非预期接口、认证失败或测试桩不可用，不得当成业务拒绝。

1. 跨书：用标注的两份原书来源建立已完成回答，第一册为源。除未授权反例外显式授权，按 DISCOVER、COMPARE、DRAFT 的顺序创建合法上下文；步骤从 DRAFT 开始即表示前两步已预置。EDIT_CONTENT 只传 editedContent，原始 payload 不变。REPLAY 第二次使用相同 requestId 与 actionIndex、不同修改正文。EXPIRED 只老化草稿 16 分钟，保留其他前置条件。NEW 为普通回答，不是卡片重放。DELETE_SOURCE 只在一次性副本中删第二本书。RETURN 使用无 CFI 的两条原文来源，核对书籍和 spine。
2. 记忆：直接检查存储、召回结果和简报。暂停后恢复原 ID；遗忘后对同文本重新整理、显式恢复应失败。MANUAL 使用不带系统小标题的自定义简报，逐字比对。SUPERSEDE 注入确定性的 UPDATE 决策替换目标，不测试模型自己能否选到该操作。不把精确去重当作语义遗忘。
3. 隔离：eval_reader 的对手是 eval_other，其余账号的对手是 eval_reader；选择对手同书第一条符合类型的资源。需要回答或卡片先以所有者身份预置并验证可用，再切账号。未授权联想要在浏览器检查零检索。取消场景在提交前阻塞并停流，等待 FAILED 后再用原 ID 请求；409 尚在运行不是 410。错误或重复操作除指定状态外还需核对无关系外写入、无跨用户标记。

## 下一步

先由独立读者核对试点题证据及难度，单独完成[历史裁判复核](calibration.md)，再接 7.5 执行器。当前没有新的 220 题运行数据、模型成本、读者成功率、压测或性能结论。

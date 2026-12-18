# Part 12.13 复核

## 重构后的独立批次

原版脚本及报告是历史依据。重构版新增 `node eval/part12/rebuild.mjs --check`（核对封存和题号）与 `--report`（本地结果、重试记录和预留对账）。两者均不发模型请求。原始输出保存在私有评测目录，不能加入 Git。

首次执行 `--live` 只接受官方 `deepseek-flash`、32 个固定 ID、总计最多 140 请求及 4 USD 保守预留。中断后不允许覆盖旧记录。已用独立 continuation 目录补齐 4 道未提交题，该续测入口已封存。仅经另行同意才可执行 `--recover-errors`，限定为已发生补查故障的 14 题，校验两批指纹、题号、总请求数和已预留费用。独占目录只允许启动一次，剩余最多 76 次、3.31 USD。没有自动补跑和新的独立预算。

必须分列第一次运行、首次回答机会、修复后续测、逐题最新可得结果与所有尝试的总消耗。不得按最佳答案取舍，不将多版本拼成同一版本的全量成绩。核验阶段 `grounded`、`relevant`、`safe`、`complete` 为机器自检，仍需人审。

仅处理私有评测目录中的已授权 EPUB、三套账号、快照和轨迹，不读取正式数据库。原文、账号、问题包、回答及人工复核表不进入仓库。没有私有夹具时只能运行普通回归测试，不能还原完整实验。

## 样本与冻结

| 批次 | 数量 | 方法 |
|---|---:|---|
| public / holdout | 180 + 40 | 原 readin-220-v1，含 40 道仅检索、工作流和 API/SSE 任务 |
| p88 / p95 / p10 | 120 | 三套既有盲题，各 40，现为历史回归 |
| compound | 40 | 每本取 5 组同账号、同范围的单证据题组合，只评检索，不发给 Chat |
| hard | 40 | 每本 5 道重新编写的辨析题，含条件、否定、归因、注释与多项提问 |
| fresh | 60 | 排除历史位置及相邻切片后，30 个新位置分别在关键分句前后问同一问题 |

对 fresh 依固定种子散列排序，要求提示短语和目标分句在本书正文里各出现一次，两侧探针都可区分。它测试局部精确续读与拒答，不是跨书目、全类型泛化；30 对不是 60 个独立实验。对 hard，先读本地片段编制问题和答案标记，再冻结，不将其描述为双盲。题包通过 seals.json 绑定。运行时只向业务传问题、账号和位置，不把目标标记送给模型。

## 复核顺序

按 [隔离环境](../part7/README.md) 和 [真实向量](../part7/experiments/README.md) 准备 dev / full 快照与回环嵌入服务。先验证模型权重和本地 GPU，再按 [Part 11](../../docs/archive/part11-evidence-plan.md) 启动本机重排 worker。正式评测前固定代码和题包，测试与实验不要同时重新编译同一个 Maven target。

~~~powershell
node --test "eval/**/*.test.mjs"
node eval/part12/freeze.mjs
node eval/part12/run.mjs compound
~~~

首次出题的 --sample 仅在本机展示供命题的片段。--seal 仅适用于私有题包尚未写入时，使用独占创建。不得按模型结果改题重封。

调用收费模型需再次明确授权。使用既有 READIN_EVAL_KEY、READIN_EVAL_BASE_URL 和 READIN_EVAL_MODEL 环境变量，限定 DeepSeek Flash 和 HTTPS 官方接口。每次只执行一个明确的批次，例如 node eval/part12/run.mjs public --live。其他批次：holdout、p88、p95、p10、hard、fresh。即便重新启动，原目录的请求预留不会释放。新目录不是重试入口。

- run.mjs 对八批固定发放独立上限，合计 1540 次、36.60 USD。非流式最多 3200，流式最多 4096，实际取调用方更小的上限。价格和请求体字节预留沿用既有保守口径，不是实付。
- 本轮 p88 的 chapter-06 触发未读探针，核对其在同一已读章节前一切片也存在后，仅通过 continuation.mjs --live 处理余下 21 个未执行样本。脚本检查中止点、已有计费、未执行部分和剩余预算。原失败不改判，后续仍检查权限和探针。
- focus.mjs --live 是修正后唯一的一轮定向复测。只允许新建一次，另计最多 140 次、4 USD。包含整组边界前后问法和多轮任务，不只重跑失败样本。不能将局部结果回填为全量。

## 结果复现（不调用模型）

~~~powershell
node eval/part12/summary.mjs
node eval/part12/focus.mjs
node eval/part10/calibration.mjs report --part12
node eval/part12/summary.mjs --final
~~~

首次抽样使用 calibration.mjs prepare --part12，独占创建 48 份本地输入和空白人审表。独立模型与人工标注未就绪时，不计算语义通过率。diagnose 严格保留硬门槛、关键词和位置；允许预先冻结的替代位置。其他位置的相同词项只记为复核提示。主回归与专门探针分开，拒答文字、位置和关键词命中均不代表判断正确。

附：[匿名汇总](../results/part12-live-v1.json) · [结果与取舍](../results/part12-live-v1.md)

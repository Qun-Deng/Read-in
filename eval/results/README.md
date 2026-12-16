# 评测索引

[Part 7.6 首轮实测](part7-live-v1.md) · [分组指标](part7-live-v1.json)

## 历史评测

以下结果只说明当时版本和语料的表现，不是 [Part 7](../part7/README.md) 的成绩。

- [检索基线](retrieval-baseline.md) 与 [pg_trgm 对照](retrieval-current-pg.md) 分别有同名 JSON，供逐题复查；[六组消融](retrieval-ablation-v1.md) 记录不同策略的收益与退化。
- [回放 v3](agent-replay-v3.md) 仍为 30 题脚本回归入口。回放次数不能折算为真实模型质量或成本。
- [真实调用 v1](agent-live-v1.md) 与 [真实调用 v2](agent-live-v2.md) 分别记录历史越界修复和路由对照，不是重复回放。

同一组题的早期回放不再重复存放，原始内容固定在迁移前的 Git 提交：
[v1：三项历史例外](https://github.com/Qun-Deng/Read-in/blob/e58fe2b40939fe9a2df5ddb60555edbdf465eb89/eval/results/agent-replay-v1.md)、
[v2：选区与人物路由](https://github.com/Qun-Deng/Read-in/blob/e58fe2b40939fe9a2df5ddb60555edbdf465eb89/eval/results/agent-replay-v2.md)。
离线可运行 `git show e58fe2b:eval/results/agent-replay-v1.md` 或替换为 v2。

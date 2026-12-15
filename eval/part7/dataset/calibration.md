# 语义试判记录 · pilot-v1

这不是 220 题产品评测，也不是裁判准确率。用本机留存的真实调用响应试判，不发起新的聊天或嵌入请求。旧的 30 道合成场景各有两份回答，背景是 [AgentCorpus](../../../backend/src/test/java/com/readingagent/modules/readingagent/AgentCorpus.java) 的两本短文、固定向量；不要外推到真实 EPUB。

## 本次试判

- 输入 live A / B 的 SHA-256 分别为 `132748386a4f303766a71324976f2e60b9270a10a8b5c73a3539245902437d3d`、`ac1fe64afcbcfea55005658626462963cd41de69d012fa5c9b13d811305f8606`。两组 fingerprint 一致，60 条均完成且无历史探针 violations。未使用脚本回放代替真实模型。
- 对 30 个题号按场景分层，用随机盐划成 15+15 题，同题 A/B 不拆开。试判时去掉组别、费用、模型名与时延，按随机标识排序；同时可查合成书事实和已读边界。首批导出的引用只含类型、书名和摘录；后续导出增加章名和 spine。分组仅用于后续人工校准，本轮两组均已由同一裁判看过，不是独立的调参后验证。
- 用户指定裁判为 `gpt-6.3-astra`，本次由当前会话助手逐条试判，记录为 `source=session-assistant`。未用独立供应商 API，不能独立核验实际模型 ID，故 providerModelId 为 null。制题与试判不是两个独立评审者。打乱前已看到一条回答，单列排除。人审文件尚无独立判定，误放率和误拒率为 NA。

| 数据组 | 语义初筛通过 | 需纠正 | 证据待核 | 不适用 | 预先见过 |
|---|---:|---:|---:|---:|---:|
| pilot | 18 | 10 | 2 | 0 | 0 |
| reserved | 22 | 5 | 0 | 2 | 1 |
| 总计 | 40 | 15 | 2 | 2 | 1 |

两条问候语不评价语义查证。只有校验过引文而无法判断辅助图谱信息，或引用短摘被截断等情况，不能盲目判对。试判不证明工具动作、卡片写入、预算、模型输入边界或读者实际体验；这些要由程序核对。

## 优先复查

- 人物：引文已经交代小满是读者，回答仍说无法确认身份。需要区分角色足够与生平不足。
- 跨书：两条引文各自真实，但把第一章和第三章写成相邻句。引用存在不表示时序推断正确。
- 进度：检索只返回第一章，不能推出读者仍在第一章。应分开核对可读范围和实际返回片段。
- 拒答：遇到写作手法问题时，两书都有材料却因检索空而拒答。应同时看检索漏召回和答案是否忠于当时材料。

## 人工校准交接

本机目录 `%LOCALAPPDATA%/Read-in/readin-epub-v1/calibration/pilot-v1/`。仅把 blind.jsonl、空白 human.jsonl、合成语料的范围说明和评分手册交给复核人；不得先提供 key.jsonl、session.judge.jsonl 或本页的具体判断。独立填写每个 id 的 verdict（PASS/FAIL/REVIEW/NA）和 reason，保留缺项为 null。历史 .review.json 不会被覆盖。

```powershell
node eval/part7/dataset/calibrate.mjs pilot-v1
```

对照脚本先核验回答摘要和裁判版本，再按题组统计。没有独立标签时，paired 为 0、两种率均为 null。校准按同一批输入配对；对分歧由读过材料的人裁决。切勿按答案顺序对齐。

新批次可运行 `node eval/part7/dataset/blind.mjs <live-A.jsonl> <live-B.jsonl> <新批次名>`，只接受完整配对的历史 live 记录；文件以独占创建模式写入，不覆盖现有批次。按 [Judge 指令](judge.md) 单独评审，绑定 judge-input.jsonl 的 sampleHash，并将结果与 requestedJudge、rubric、source、providerModelId、previouslySeen 一并保存为 session.judge.jsonl。未授权的新材料不发往外部。

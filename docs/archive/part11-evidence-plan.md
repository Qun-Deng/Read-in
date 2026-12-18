# Part 11 · 最后一轮伴读能力升级

本轮固定在单 Agent、已有权限校验和原有流式终态协议上。检索需要几类证据、生成内容可否展示、是否值得多做一次模型调用，分别判断。不迁移向量库，不新增写操作，不改变阅读范围。

## 1. 分项取证与上下文

- EvidencePlan 只处理有明确分项线索的短问句，最多两项。单个关系问题不因一个“和”就拆开。两本书继续由 ComparisonRequest 解析、按所有权匹配版本。
- 已读范围的复合事实问题先走受限原文工具。分项词项命中不足时，在原工具额度内并行补查缺项，而非再启动几轮模型规划。plan:coverage 是词项覆盖，不能解释为事实完整。仅有一条有效引文的双项问题会保守标为部分支持，即使一句话有时足以回答两项。
- 事实装配在可见片段内为每项最匹配的候选预留次序，不绕过原有 token 预算。权限校验、可见前缀、章节下界均先于文本精排。历史和别名仍然只能解释指代。

## 2. 检索消融

三个开关默认关闭。retrieval.multi-stage 使用 Part 10 的直接命中池，要求 PGroonga 与向量索引。retrieval.multi-query 在该路径额外使用至多两个词法查询，复用整问向量，各项优先一席，剩余按原查询排序，按切片 ID 去重。复用向量避免重复嵌入，并不等价于逐项语义召回。

retrieval.child-windows 在相同候选池对每个已裁剪父片段最多取六个 320 字符窗口，步长 256；取最高排名子窗口对应的父片段，引用和打分仍按父切片。它是查询时的局部精排，不是单独的子向量索引。开启外部重排时会增加输入量。本轮 Cross-Encoder 实验只把已裁剪文本送至本机，严格模式拒绝空响应和不完整排序。未为线上配置新的外部服务。

## 3. 主张与出处

事实输出沿用本轮句子 ID，新增逐字主体、动作或判断、FACT / REPORT / GUESS。服务端核对字段在句子中，区分预测与结果、转述与独立证实；部分高风险问法还检查动作和转折。推测与转述不抽离为肯定短答。旧格式仍做出处和文本风险检查。VERIFIED 仅指通过现有核验，不能证明所有自然语言推论正确。

跨书先确定每本书的主题，保留引号内的连词。长材料没有完整关键词时按局部相关性选窗。分侧主题要求模型明确标记 DIRECT，并把事件绑定到逐字引文；只有相关但非同一事件、引用另一侧或未核实的材料不能拼成完整比较。共同主题兼容原有引用格式。补查仍限于缺失一侧，最后只对可共同支持的维度生成比较。事件是否真正对应仍需独立复核。

## 4. 低成本直答

MEMORY_RECALL 仅处理书架级、无选区、无历史、无外部知识、无提示参数的简单偏好询问。只查当前用户最近 100 条有效 PREFERENCE_HINT，不读取手写简报、其他会话或书中原文。无记录说明无法确认，多条不同记录先澄清，不靠新旧次序决定冲突。命中时明确来源为自动记忆，不视为读者已确认的永久事实。零模型、零工具、零异步标题及记忆整理，沿用原对话提交与重放。

## 5. 运行与验收

使用 [Part 7 隔离环境](../../eval/part7/README.md) 和 [向量快照](../../eval/part7/experiments/README.md)。本地实验使用 BAAI/bge-reranker-base 快照 2cfc18c9415c912f9d8155881c133215df768a70，在私有评测目录的 bge-rerank-2cfc18c 中放置 safetensors、配置和 tokenizer。仅加载本地文件，校验权重 SHA-256。先启动 python eval/part11/rerank.py，再执行：

~~~powershell
node eval/part7/runner/cli.mjs run p11-multi-query --phase all --unlock-holdout readin-220-v1 --family retrieval --bge --feature multi-query --arms AB
node eval/part7/runner/cli.mjs run p11-child-windows --phase all --unlock-holdout readin-220-v1 --family retrieval --bge --feature child-windows
node eval/part7/runner/cli.mjs run p11-cross-encoder-v2 --phase all --unlock-holdout readin-220-v1 --family retrieval --bge --feature cross-encoder
node eval/part7/runner/cli.mjs run p11-child-encoder --phase all --unlock-holdout readin-220-v1 --family retrieval --bge --feature child-encoder
node eval/part11/ablation.mjs
node eval/part11/compound.mjs run
~~~

真实模型回归单独授权。主回归启用 multi-query，非流式 3200、流式最高 4096；新旧盲题非流式 1600、流式最高 4096。冻结后不依据当轮消融或盲题结果切换实验臂。可在保留私有轨迹时离线复核：

~~~powershell
node eval/part8/freeze.mjs --part11
node eval/part8/blind.mjs report-replay11
node eval/part8/blind.mjs report-blind11
node eval/part8/blind.mjs report-audit-blind11
node eval/part8/blind.mjs report-guard-blind11
node eval/part11/compound.mjs
node eval/part8/compare.mjs --part11
node eval/part10/calibration.mjs report --part11
~~~

章节和所有权越界仍触发停机。位置命中、文本包含、自动门槛、独立语义评分是四类不同证据。模型调用延时不含零调用任务；直答数量单列，不让零调用拉低模型 P95。

补充取证仅针对首轮未产生供应商用量的拦截项，不重跑已有模型回答。原始全量和首轮盲题判定不变。核验相邻切片偏移时，必须同用户、同书、同 spine、相邻正文，且前一切片末尾与后一切片开头完整且唯一重叠，两个终点对应同一个字符。若未读前 12 字在当前已读前缀中重复，则逐字扩展探针至可区分，最长 96 字，无唯一探针则不执行。该验证仅启用于单列补测，原 40 题和原评测通道未改口径。

补测之后单独修正注释、指定版本问法和条件句。指定版本问题不走开放选段解释；明确询问条件时可引用完整条件句，不把它摘成无条件断言。此后重放上述 10 题和 10 道公开回归题，仅用于定向检查。三次追加运行按所属批次合并费用，不覆盖首轮结果。见 [Part 11.7 实测](../../eval/results/part11-live-v1.md)。

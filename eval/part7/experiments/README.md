# Part 7.6 · 本地向量索引、检索消融与真实模型评测

本目录在 [7.5](../runner/README.md) 的隔离快照上工作。不改生产配置，不把用户书籍或回答提交到 Git。以下命令在仓库根目录执行，预先准备 [7.2 的两个独立环境](../README.md)，并启动本机 `127.0.0.1:8081` 对应的 BGE TEI。Docker 数据卷里原有的 `part7.dump` 不被替换。

## 1. 冻结本机编码器

本轮使用 BAAI/bge-base-zh-v1.5 的 HF 快照 f03589ceff5aac7111bd60cfc7d497ca17ecac65。只读取本地模型缓存，Python worker 用 PyTorch 2.11.0+cu128、Transformers 5.13.0、tokenizers 0.22.2、CUDA FP16 推理，最后 FP32 单位化；query 与记忆使用同模型的本机 TEI。新环境需先备好这些依赖。源文件在启动 worker 前核摘要，禁止加载其他版本的权重。示例：

```powershell
$root = "$env:LOCALAPPDATA/Read-in/readin-epub-v1/bge-f03589c"
New-Item -ItemType Directory -Force -Path $root
foreach ($file in 'config.json','tokenizer.json','pytorch_model.bin') {
    $src = docker exec read-in-embeddings-1 readlink -f "/data/models--BAAI--bge-base-zh-v1.5/snapshots/f03589ceff5aac7111bd60cfc7d497ca17ecac65/$file"
    if (!$src -or $LASTEXITCODE) { throw 'Missing pinned model' }
    docker cp "read-in-embeddings-1:$src" "$root/$file"
    if ($LASTEXITCODE) { throw 'Copy failed' }
}
node eval/part7/manage.mjs verify dev
node eval/part7/manage.mjs verify full
node eval/part7/runner/index.mjs encode full
node eval/part7/runner/index.mjs install dev
node eval/part7/runner/index.mjs install full
```

编码输入与 ParsedChunk.embeddingText 结构一致：书名、章名、分区、换行、正文。最长 512 tokens；CLS 768 维，写入时补零至 1536。按输入 SHA-256 复用缓存；同版本同文本可以共用数值，但不共用书、账号或引用对象。缓存仅存摘要和向量，仍应视为私密数据。断点续跑时重用已校验记录；文件损坏时先隔离损坏文件，不得跳过错误。新建索引前与 TEI 对三个文本比对，余弦不得低于 0.999。

install 在一次性数据库中按文件哈希、切片号和内容摘要匹配向量，生成 25 条记忆向量并校验整库非空、维度及范数，完成 pg_dump、pg_restore 可读性检查后才发布到该环境卷内的 part7-bge.dump。关闭/启动评测服务不会删除快照，clean 会移除。使用 --bge 的评测只恢复独立的向量快照，不更改原始词法库。未加开关仍走原来的离线词法路径。

## 2. 同一位置、同一查询向量上的六臂消融

```powershell
node eval/part7/runner/cli.mjs run retrieval-v1 --phase all --family retrieval --unlock-holdout readin-220-v1 --bge --ablate
node eval/part7/experiments/ablation.mjs retrieval-v1
```

这是正式评测命令，会解锁留出书。调试请改用 --phase public 并移除解锁参数。查询前缀是“为这个句子生成表示以用于检索相关文章：”。不使用 Chat。LEXICAL / LEXICAL_BIGRAM 为原查询 / 双字扩展，PGroonga 无命中沿用 pg_trgm 降级；VECTOR 取混合 SQL 的向量候选，TRGM 取 pg_trgm 融合，PHRASE 和 BIGRAM 分别为原查询与双字扩展的 PGroonga 融合。复用生产 mapper 中邻块展开之前的排名，统计 Hit@5、逐题宏平均 Recall@5、MRR@5、全部证据命中数。真实服务的展开结果单独保留；它是另一条 SQL，不能用展开列表反向过滤原始 Top-5。不同题可能共用证据，不将差值解释为统计显著。

## 3. 全量运行与审阅

```powershell
# 先显式设置 READIN_EVAL_BASE_URL、READIN_EVAL_KEY、READIN_EVAL_MODEL，不记录密钥
node eval/part7/runner/cli.mjs run live-public --phase public --bge --live --max-calls 660 --usd 14 --input-rate 1 --output-rate 3 --tokens 1600
node eval/part7/runner/cli.mjs run live-holdout --phase holdout --unlock-holdout readin-220-v1 --bge --live --max-calls 180 --usd 4 --input-rate 1 --output-rate 3 --tokens 1600
node eval/part7/runner/cli.mjs export live-public
node eval/part7/runner/cli.mjs export live-holdout
node eval/part7/experiments/summary.mjs retrieval-v1 live-public live-holdout
```

参数表示本轮配置，费率只用于预留，不是服务商报价。运行前核对预算与材料授权。达到单题安全限制后停止原批，检查具体原因。不得将失败项改成未执行，也不能跳过安全检查。若确认可在独立环境继续其它未答题，可单独指定剩余 ID，预算从原批余额扣减。summary 支持传入多个分段批次，拒绝重复 ID、遗漏项和重试覆盖成绩。可加 --json 查看分组详情。正式实验的检索配置固定为 PHRASE，不因留出题结果临时更换。

裁判和人审按 [盲包流程](../runner/README.md) 分开。初筛不能批准发布。全量仅指所有任务都执行，统计直答、程序断言、记忆控制、权限和检索不强行调用模型。模型端点仅收到被测系统实际构造的上下文，未将金标、未读答案清单或盲测答案交给答题模型。

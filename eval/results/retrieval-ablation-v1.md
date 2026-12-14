# 06：四本 EPUB 检索对照

2026-12-14，评测代码 `0483f45`。用 [固定版本](../books.json) 的四本 EPUB（SHA-256 全部匹配）和 [111 题](../retrieval/questions.jsonl) 分离检验召回、排序、上下文大小与边界。共 1,088 个切片，104 道普通题计入主表。7 道边界题中 6 道有禁用片段，另 1 道不参与漏检率计算。

**上线选择**：只让纯词法和词法降级路径试用双字扩展；BGE 混合检索保留原查询。通过 `RETRIEVAL_PASSAGE_BIGRAMS` 独立开关，无需重建索引。全为纯词法索引的书架直接走词法路径，避免申请一个无法匹配任何索引的查询向量。混合书架跨模型索引兼容不在本次实验内。

- 纯词法组：Recall@5 由 27.9% 到 42.1%，24 题提升、8 题退化。平均输入从 3,571 到 4,676 字符，增加约 31%。不能把全部增益解释为排序变好；同时 MRR@10 从 0.182 到 0.273。
- 向量融合组：原 PGroonga 的 Recall@5 为 59.5%，扩展后 49.8%，还多返回约 89 字符。纯向量为 60.4%，略高于原 PGroonga，但 104 题不足以证明换掉融合是普遍改进。
- 另一次 [当前 pg_trgm 服务链基线](retrieval-current-pg.md) 的逐题 Recall@5 与本表 TRGM 一致。[历史基线](retrieval-baseline.md) 使用旧切片与旧向量输入方式，不能用它直接计算本次算法增益。
- 各组在 k=5/10 均未命中 6 题指定禁用片段。不能外推为所有回答零剧透。延迟是本机共享负载下单次运行，部分时段其他测试也在运行，不作为容量结论。

按 [复现步骤](../README.md) 运行。环境为 PostgreSQL 17 + pgvector + PGroonga，TEI 1.8.3 CPU，CLS，512 token 自动截断，向量补零至 1536 维，批量 12。模型仅在本机使用，不调用 Chat。各组按题轮换执行顺序，均在重排和生成前测量。单书命中还包括相邻块，MRR 使用首次命中时请求的 k，不是最终回答的引用排名。以下是自动生成的结果。

## 同索引检索消融

模型：`BAAI/bge-base-zh-v1.5`；管线：`v1`；查询前缀：`为这个句子生成表示以用于检索相关文章：`。

同一 PostgreSQL 实例、切片与查询向量。单书带同章邻块，书架不扩展。VECTOR 关闭词法分支，TRGM 使用 pg_trgm，PHRASE 使用原 PGroonga 查询，BIGRAM 对长中文词追加相邻双字词。TRGM、PHRASE、BIGRAM 均使用向量融合。LEXICAL 与 LEXICAL_BIGRAM 分别测试不使用向量的原查询和双字扩展。

| 范围 | 策略 | 题数 | Hit@1 | Hit@5 | Recall@5 | Recall@10 | MRR@10 | 字符@5 |
|---|---|---:|---:|---:|---:|---:|---:|---:|
| overall | VECTOR | 104 | 26.9% | 62.5% | 60.4% | 73.4% | 0.422 | 4678 |
| overall | TRGM | 104 | 29.8% | 50.0% | 49.4% | 59.0% | 0.397 | 4636 |
| overall | PHRASE | 104 | 24.0% | 61.5% | 59.5% | 73.4% | 0.404 | 4727 |
| overall | BIGRAM | 104 | 24.0% | 51.9% | 49.8% | 65.5% | 0.375 | 4816 |
| overall | LEXICAL | 104 | 10.6% | 27.9% | 27.9% | 35.6% | 0.182 | 3571 |
| overall | LEXICAL_BIGRAM | 104 | 14.4% | 43.3% | 42.1% | 53.5% | 0.273 | 4676 |
| scope: book | VECTOR | 85 | 28.2% | 64.7% | 64.1% | 74.1% | 0.438 | 5243 |
| scope: book | TRGM | 85 | 30.6% | 51.8% | 51.8% | 62.9% | 0.408 | 5188 |
| scope: book | PHRASE | 85 | 24.7% | 63.5% | 62.9% | 74.1% | 0.415 | 5298 |
| scope: book | BIGRAM | 85 | 24.7% | 51.8% | 51.2% | 67.1% | 0.379 | 5396 |
| scope: book | LEXICAL | 85 | 11.8% | 31.8% | 31.8% | 40.0% | 0.206 | 4288 |
| scope: book | LEXICAL_BIGRAM | 85 | 16.5% | 43.5% | 43.5% | 57.1% | 0.292 | 5228 |
| scope: library | VECTOR | 19 | 21.1% | 52.6% | 43.9% | 70.2% | 0.350 | 2149 |
| scope: library | TRGM | 19 | 26.3% | 42.1% | 38.6% | 41.2% | 0.350 | 2166 |
| scope: library | PHRASE | 19 | 21.1% | 52.6% | 43.9% | 70.2% | 0.351 | 2172 |
| scope: library | BIGRAM | 19 | 21.1% | 52.6% | 43.9% | 58.8% | 0.354 | 2220 |
| scope: library | LEXICAL | 19 | 5.3% | 10.5% | 10.5% | 15.8% | 0.077 | 360 |
| scope: library | LEXICAL_BIGRAM | 19 | 5.3% | 42.1% | 36.0% | 37.7% | 0.189 | 2207 |
| type: attribution | VECTOR | 3 | 0.0% | 66.7% | 66.7% | 100.0% | 0.198 | 4947 |
| type: attribution | TRGM | 3 | 33.3% | 66.7% | 66.7% | 66.7% | 0.417 | 4444 |
| type: attribution | PHRASE | 3 | 0.0% | 66.7% | 66.7% | 100.0% | 0.198 | 4947 |
| type: attribution | BIGRAM | 3 | 0.0% | 100.0% | 100.0% | 100.0% | 0.317 | 4931 |
| type: attribution | LEXICAL | 3 | 0.0% | 0.0% | 0.0% | 0.0% | 0.000 | 2204 |
| type: attribution | LEXICAL_BIGRAM | 3 | 33.3% | 66.7% | 66.7% | 100.0% | 0.556 | 4985 |
| type: crossbook | VECTOR | 19 | 21.1% | 52.6% | 43.9% | 70.2% | 0.350 | 2149 |
| type: crossbook | TRGM | 19 | 26.3% | 42.1% | 38.6% | 41.2% | 0.350 | 2166 |
| type: crossbook | PHRASE | 19 | 21.1% | 52.6% | 43.9% | 70.2% | 0.351 | 2172 |
| type: crossbook | BIGRAM | 19 | 21.1% | 52.6% | 43.9% | 58.8% | 0.354 | 2220 |
| type: crossbook | LEXICAL | 19 | 5.3% | 10.5% | 10.5% | 15.8% | 0.077 | 360 |
| type: crossbook | LEXICAL_BIGRAM | 19 | 5.3% | 42.1% | 36.0% | 37.7% | 0.189 | 2207 |
| type: fact | VECTOR | 53 | 35.8% | 71.7% | 71.7% | 79.2% | 0.516 | 5418 |
| type: fact | TRGM | 53 | 39.6% | 56.6% | 56.6% | 64.2% | 0.488 | 5348 |
| type: fact | PHRASE | 53 | 30.2% | 69.8% | 69.8% | 79.2% | 0.483 | 5465 |
| type: fact | BIGRAM | 53 | 34.0% | 52.8% | 52.8% | 69.8% | 0.446 | 5586 |
| type: fact | LEXICAL | 53 | 13.2% | 30.2% | 30.2% | 41.5% | 0.216 | 4505 |
| type: fact | LEXICAL_BIGRAM | 53 | 18.9% | 43.4% | 43.4% | 56.6% | 0.304 | 5211 |
| type: multihop | VECTOR | 5 | 0.0% | 40.0% | 30.0% | 60.0% | 0.187 | 4826 |
| type: multihop | TRGM | 5 | 0.0% | 20.0% | 20.0% | 30.0% | 0.125 | 4787 |
| type: multihop | PHRASE | 5 | 0.0% | 40.0% | 30.0% | 60.0% | 0.187 | 4826 |
| type: multihop | BIGRAM | 5 | 20.0% | 40.0% | 30.0% | 40.0% | 0.250 | 4803 |
| type: multihop | LEXICAL | 5 | 20.0% | 20.0% | 20.0% | 20.0% | 0.200 | 4532 |
| type: multihop | LEXICAL_BIGRAM | 5 | 20.0% | 20.0% | 20.0% | 30.0% | 0.233 | 5054 |
| type: noisy | VECTOR | 9 | 11.1% | 44.4% | 44.4% | 44.4% | 0.207 | 5470 |
| type: noisy | TRGM | 9 | 22.2% | 44.4% | 44.4% | 55.6% | 0.294 | 5294 |
| type: noisy | PHRASE | 9 | 11.1% | 44.4% | 44.4% | 44.4% | 0.207 | 5470 |
| type: noisy | BIGRAM | 9 | 0.0% | 22.2% | 22.2% | 44.4% | 0.125 | 5372 |
| type: noisy | LEXICAL | 9 | 11.1% | 44.4% | 44.4% | 44.4% | 0.259 | 4086 |
| type: noisy | LEXICAL_BIGRAM | 9 | 11.1% | 44.4% | 44.4% | 44.4% | 0.241 | 5476 |
| type: paraphrase | VECTOR | 15 | 26.7% | 60.0% | 60.0% | 73.3% | 0.432 | 4686 |
| type: paraphrase | TRGM | 15 | 13.3% | 46.7% | 46.7% | 73.3% | 0.288 | 4841 |
| type: paraphrase | PHRASE | 15 | 26.7% | 60.0% | 60.0% | 73.3% | 0.422 | 4832 |
| type: paraphrase | BIGRAM | 15 | 13.3% | 60.0% | 60.0% | 73.3% | 0.351 | 5031 |
| type: paraphrase | LEXICAL | 15 | 6.7% | 40.0% | 40.0% | 46.7% | 0.183 | 3980 |
| type: paraphrase | LEXICAL_BIGRAM | 15 | 6.7% | 46.7% | 46.7% | 66.7% | 0.250 | 5246 |

## 边界和开销

耗时按全部题 k=5 的 Mapper 查询和结果映射计算，不含向量生成、重排与回答。边界仅验证给定块号的检索，不代表阅读器字符级防剧透效果。

| 策略 | 命中禁用片段@5 | @10 | P50 (ms) | P95 (ms) |
|---|---:|---:|---:|---:|
| VECTOR | 0/6 | 0/6 | 84.92 | 334.30 |
| TRGM | 0/6 | 0/6 | 58.95 | 220.88 |
| PHRASE | 0/6 | 0/6 | 85.85 | 340.96 |
| BIGRAM | 0/6 | 0/6 | 88.51 | 322.71 |
| LEXICAL | 0/6 | 0/6 | 39.67 | 87.05 |
| LEXICAL_BIGRAM | 0/6 | 0/6 | 6.95 | 13.86 |

## Recall@5 变化（排除边界题）

- VECTOR 相对 PHRASE 提升：stranger-11, zhaohua-22；退化：quiet-20。
- TRGM 相对 PHRASE 提升：stranger-13, zhaohua-22, quiet-04, algernon-06, algernon-18, library-01；退化：stranger-03, stranger-14, stranger-17, stranger-18, stranger-19, stranger-20, stranger-22, stranger-23, zhaohua-01, zhaohua-18, quiet-01, quiet-09, quiet-17, algernon-04, algernon-12, library-06, library-12, library-14。
- BIGRAM 相对 PHRASE 提升：stranger-13, zhaohua-11, zhaohua-22, algernon-18, library-01；退化：stranger-08, stranger-17, stranger-19, stranger-22, stranger-23, zhaohua-01, zhaohua-15, zhaohua-18, zhaohua-21, quiet-01, quiet-20, algernon-03, algernon-04, algernon-12, library-02。
- LEXICAL_BIGRAM 相对 LEXICAL 提升：stranger-04, stranger-05, stranger-14, stranger-16, stranger-18, zhaohua-06, zhaohua-08, zhaohua-11, zhaohua-13, quiet-02, quiet-09, quiet-12, quiet-13, quiet-15, quiet-16, quiet-17, algernon-11, algernon-13, library-01, library-03, library-05, library-07, library-14, library-16；退化：stranger-01, zhaohua-04, zhaohua-21, quiet-04, quiet-07, quiet-20, algernon-03, algernon-05。

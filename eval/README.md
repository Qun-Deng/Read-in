# Read-in 评测

最新：[Part 7.6 八书实测与发布阻断项](results/part7-live-v1.md) · [真实 BGE 索引与六臂消融](part7/experiments/README.md)。

当前入口：[Part 7 离线语料、账号和快照](part7/README.md) · [7.4 正式题集与评分标准](part7/dataset/README.md) · [7.5 执行器与 A/B 报告](part7/runner/README.md)。只准备数据时不要运行下面的检索实验或旧 live 命令，它们可能请求模型。

| 资产 | 运行边界 |
|---|---|
| [八本书的版本清单](part7/manifest.json) | 开发和留出分开；首次执行与初筛已完成，正式回答质量待独立复核 |
| [111 道检索题](retrieval/questions.jsonl) | 四本旧版书的历史检索回归，不能直接迁移答案或与八本书合计 |
| [30 道 Agent 题](agent/README.md) | 两本合成书的契约回归；保留脚本、人工复核和真实调用报告，区分模型与回放 |
| [历史结果索引](results/README.md) | 同一回放仅保留最后版本为入口，旧版已固定到 Git 历史 |

## Retrieval evaluation (historical corpus)

A fixed question set over four Chinese books, run against the real EPUB parser, index writer and
retrieval services, so every retrieval change can be measured before and after.

## Books

The books are copyrighted editions and are **not** in the repository. Put your own copies in
`eval/books/` (ignored by git) under the file names in [`books.json`](books.json). The runner checks
each file's SHA-256, because the labels are exact quotes from these editions.

| Book | Edition | What it tests |
|---|---|---|
| 局外人 | 上海译文出版社，柳鸣九 译 | Two parts with repeated chapter titles; a critical essay before chapter 1 that reveals the ending |
| 朝花夕拾（典藏对照本） | 中华书局 | Lu Xun's essays alternating with Zhou Zuoren's longer commentary |
| 西线无战事 | 上海文艺出版社，姜乙 译 | Flat table of contents; a translator's afterword after the ending |
| 献给阿尔吉侬的花束 | 广西师范大学出版社 | Deliberate misspellings in the narrator's early reports |

## Questions

[`retrieval/questions.jsonl`](retrieval/questions.jsonl), one question per line:

```json
{"id": "stranger-05", "scope": "book", "book": "the-stranger", "type": "noisy",
 "question": "萨拉玛诺每天几点出门遛狗？",
 "gold": [{"book": "the-stranger", "quote": "上午十一时，傍晚六时，老头都要牵狗散步"}]}
```

- `scope`: `book` searches one book (the reading chat's path, `RagRetrievalService`);
  `library` searches every book (the assistant's path, `CrossBookChunkSearchTool`).
- `gold`: short exact quotes that answer the question. A result counts as a hit when a returned chunk
  contains a quote (compared after NFKC normalization with whitespace removed). Quotes, not chunk ids,
  so the labels survive changes to parsing and chunking. The runner fails if a quote is not inside a
  single chunk.
- `readUpTo` and `forbidden` (type `spoiler`): the reader has read up to the chunk containing
  `readUpTo`; any returned chunk containing a `forbidden` quote is a spoiler leak.
- Types: `fact`, `paraphrase` (the question's wording differs from the text), `noisy` (misspelled names
  or text), `multihop` (two quotes needed), `attribution` (commentary rather than the essay),
  `crossbook`, `spoiler`.

## Running

From `backend/`, with Docker running and an embedding endpoint configured as for the application
(see "Models" in the main README). The committed reports use the local model:

```bash
docker compose --profile local-models up -d embeddings
export EMBEDDING_BASE_URL=http://127.0.0.1:8081 EMBEDDING_API_KEY=local \
       EMBEDDING_MODEL=BAAI/bge-base-zh-v1.5 EMBEDDING_ZERO_PAD=true \
       EMBEDDING_QUERY_INSTRUCTION='为这个句子生成表示以用于检索相关文章：'
./mvnw test -Peval -Deval.label=baseline
```

With OpenAI embeddings, set `OPENAI_API_KEY` instead. Embeddings are cached in `eval/.cache/`
(ignored by git) by model and text, so re-running after a retrieval change only embeds new text. The
first run embeds all four books (about 40 minutes for the local model on two CPU cores).

Without any endpoint, `-Deval.embeddings=hash` runs the whole harness with a local hashed n-gram
embedding. That checks the labels and the plumbing; its numbers are not a real model's.

Reports go to `eval/results/retrieval-<label>.md` and `.json`; they contain metrics and question ids
only, no book text.

## Recorded baseline

### Controlled ablation

See the [six-arm comparison](results/retrieval-ablation-v1.md) and the
[current pg_trgm service baseline](results/retrieval-current-pg.md) with
[per-question results](results/retrieval-current-pg.json). Expansion is for lexical fallback
only: the same change reduced Recall@5 under vector fusion.

With the same four verified books and embedding configuration, run from `backend`:

```powershell
$env:TEST_POSTGRES_PGROONGA_IMAGE = 'readin-postgres:pg17-pgroonga'
.\mvnw.cmd test -Peval "-Dtest=RetrievalEvaluationTest" "-Deval.pgroonga=true" "-Deval.ablation=true" "-Deval.label=local"
```

Build that image from `infra/postgres` first, or leave the image variable unset for Testcontainers
to build it. All six arms share one parsed corpus, index and reading bounds. Vector arms use the
same query embedding. The
mapper receives an empty lexical query for VECTOR (no lexical hits or literal boost), the existing
pg_trgm fusion for TRGM, the original PGroonga expression for PHRASE, or that expression plus
bounded Han pairs for BIGRAM. LEXICAL and LEXICAL_BIGRAM do not use the vectors and test the
original and expanded PGroonga expressions respectively, with the same single-book trigram
fallback on an empty result. Arm order rotates per question. The experiment bypasses external
rerankers and measures only mapper lookup and result mapping at k=5, not embedding or answer latency.

Read `target/retrieval-eval/local/comparison.md` plus the per-arm JSON files. A change in returned
characters or a new forbidden hit matters even when overall recall improves. Compare only reports
from the same run. Do not commit EPUBs, embedding caches or raw model responses.

### Historical measurement

The [baseline report](results/retrieval-baseline.md) and its [per-question results](results/retrieval-baseline.json) were generated at commit `526b702`. The run used the local `BAAI/bge-base-zh-v1.5` model, the query instruction and zero-padding shown above, and `EMBEDDING_BATCH_SIZE=12` to fit the local CPU server's request timeout.

## Metrics

For each question the runner requests k = 1…10 matches and records the smallest k whose results
contain a gold quote.

- **Hit@k**: a gold quote is among the results for k matches.
- **Recall@k**: the share of a question's gold quotes found (differs from Hit@k only for multi-quote questions).
- **MRR@10**: mean of 1 / first-hit k.
- **Context chars@5**: characters handed to the model at k = 5, including neighbouring chunks the book
  path adds. Report it next to recall: larger chunks raise recall simply by returning more text.
- **Leak rate**: the share of spoiler questions whose results contain a forbidden passage.

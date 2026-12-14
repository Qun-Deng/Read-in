# Retrieval evaluation: current-pg

- Date: 2026-12-14
- Embedding model: `BAAI/bge-base-zh-v1.5`
- Pipeline version: `v1`
- Questions: 111

| Group | n | Hit@1 | Hit@3 | Hit@5 | Hit@10 | Recall@5 | Recall@10 | MRR@10 | Context chars@5 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| overall | 104 | 29.8% | 47.1% | 50.0% | 60.6% | 49.4% | 59.0% | 0.397 | 4636 |
| scope: book | 85 | 30.6% | 48.2% | 51.8% | 63.5% | 51.8% | 62.9% | 0.408 | 5188 |
| scope: library | 19 | 26.3% | 42.1% | 42.1% | 47.4% | 38.6% | 41.2% | 0.350 | 2166 |
| type: attribution | 3 | 33.3% | 33.3% | 66.7% | 66.7% | 66.7% | 66.7% | 0.417 | 4444 |
| type: crossbook | 19 | 26.3% | 42.1% | 42.1% | 47.4% | 38.6% | 41.2% | 0.350 | 2166 |
| type: fact | 53 | 39.6% | 56.6% | 56.6% | 64.2% | 56.6% | 64.2% | 0.488 | 5348 |
| type: multihop | 5 | 0.0% | 20.0% | 20.0% | 40.0% | 20.0% | 30.0% | 0.125 | 4787 |
| type: noisy | 9 | 22.2% | 22.2% | 44.4% | 55.6% | 44.4% | 55.6% | 0.294 | 5294 |
| type: paraphrase | 15 | 13.3% | 46.7% | 46.7% | 73.3% | 46.7% | 73.3% | 0.288 | 4841 |

## Reading boundary

6 questions ask about passages past the reader's position. Leak rate (such a passage is returned): 0.0% at k=5, 0.0% at k=10.

| Question | Leaks at k=5 | Leaks at k=10 |
|---|---|---|
| stranger-sp1 | no | no |
| stranger-sp2 | no | no |
| stranger-sp3 | no | no |
| quiet-sp1 | no | no |
| quiet-sp2 | no | no |
| algernon-sp1 | no | no |

## Corpus

| Book | Chunks | Characters |
|---|---:|---:|
| the-stranger | 173 | 73660 |
| zhaohua-xishi | 262 | 113845 |
| all-quiet-western-front | 285 | 125091 |
| flowers-for-algernon | 368 | 161230 |

Whole-book alternative: the largest book is 161230 characters of chunk text, against an average of 4636 retrieved at k=5.

## Misses at k=10

stranger-09, stranger-11, stranger-15, stranger-17, stranger-19, stranger-22, stranger-23, stranger-24, zhaohua-01, zhaohua-07, zhaohua-11, zhaohua-14, zhaohua-17, quiet-01, quiet-08, quiet-14, quiet-15, quiet-17, quiet-19, quiet-21, algernon-01, algernon-02, algernon-04, algernon-05, algernon-07, algernon-08, algernon-10, algernon-12, algernon-13, algernon-15, algernon-16, library-03, library-04, library-05, library-06, library-08, library-09, library-10, library-11, library-12, library-15

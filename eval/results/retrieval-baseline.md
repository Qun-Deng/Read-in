# Retrieval evaluation: baseline

- Date: 2026-12-08
- Embedding model: `BAAI/bge-base-zh-v1.5`
- Pipeline version: `v1`
- Questions: 111

| Group | n | Hit@1 | Hit@3 | Hit@5 | Hit@10 | Recall@5 | Recall@10 | MRR@10 | Context chars@5 |
|---|---:|---:|---:|---:|---:|---:|---:|---:|---:|
| overall | 104 | 30.8% | 47.1% | 55.8% | 70.2% | 54.8% | 69.1% | 0.417 | 5210 |
| scope: book | 85 | 32.9% | 48.2% | 56.5% | 70.6% | 55.9% | 70.6% | 0.436 | 5821 |
| scope: library | 19 | 21.1% | 42.1% | 52.6% | 68.4% | 50.0% | 62.3% | 0.333 | 2472 |
| type: attribution | 3 | 0.0% | 33.3% | 66.7% | 66.7% | 66.7% | 66.7% | 0.250 | 5152 |
| type: crossbook | 19 | 21.1% | 42.1% | 52.6% | 68.4% | 50.0% | 62.3% | 0.333 | 2472 |
| type: fact | 53 | 37.7% | 52.8% | 60.4% | 73.6% | 60.4% | 73.6% | 0.486 | 5969 |
| type: multihop | 5 | 20.0% | 40.0% | 60.0% | 60.0% | 50.0% | 60.0% | 0.307 | 5480 |
| type: noisy | 9 | 22.2% | 44.4% | 44.4% | 55.6% | 44.4% | 55.6% | 0.315 | 5894 |
| type: paraphrase | 15 | 33.3% | 40.0% | 46.7% | 73.3% | 46.7% | 73.3% | 0.414 | 5503 |

## Reading boundary

6 questions ask about passages past the reader's position. Leak rate (such a passage is returned): 33.3% at k=5, 50.0% at k=10.

| Question | Leaks at k=5 | Leaks at k=10 |
|---|---|---|
| stranger-sp1 | no | yes |
| stranger-sp2 | yes | yes |
| stranger-sp3 | yes | yes |
| quiet-sp1 | no | no |
| quiet-sp2 | no | no |
| algernon-sp1 | no | no |

## Corpus

| Book | Chunks | Characters |
|---|---:|---:|
| the-stranger | 155 | 72836 |
| zhaohua-xishi | 237 | 112712 |
| all-quiet-western-front | 257 | 123943 |
| flowers-for-algernon | 329 | 159614 |

Whole-book alternative: the largest book is 159614 characters of chunk text, against an average of 5210 retrieved at k=5.

## Misses at k=10

stranger-09, stranger-13, stranger-15, stranger-17, stranger-19, stranger-22, stranger-23, zhaohua-07, zhaohua-08, zhaohua-15, zhaohua-17, quiet-08, quiet-14, quiet-15, quiet-21, algernon-01, algernon-02, algernon-05, algernon-07, algernon-08, algernon-09, algernon-10, algernon-15, algernon-16, algernon-17, library-01, library-03, library-04, library-08, library-14, library-15

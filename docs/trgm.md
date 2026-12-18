# 为什么保留内容 trigram 索引

**本次不删除 `idx_book_chunks_content_trgm`，不改已发布迁移。** 这是证据不足时保守保留，并非已证明当前检索一定用它。索引有写入和存储开销；退出前要单独确认收益。

[V21](../backend/src/main/resources/db/migration/V21__hybrid_rag_and_spoiler_guard.sql) 建立 `pg_trgm` 和 `gin(content gin_trgm_ops)`。[V28](../backend/src/main/resources/db/migration/V28__pgroonga_hybrid_search.sql) 仅在扩展可用时增加 PGroonga，并没有替换前者。
[单书](../backend/src/main/java/com/readingagent/modules/rag/service/RagRetrievalService.java)和[跨书](../backend/src/main/java/com/readingagent/modules/retrieval/service/LibraryPassageRetrievalService.java)都需考虑没有 PGroonga 或清洗后没有可用搜索式的分支。[Mapper](../backend/src/main/java/com/readingagent/modules/pipeline/chunk/mapper/BookChunkMapper.java) 的回退用 `strpos` 和 `word_similarity(lower(query), lower(content))`。**依赖扩展函数不等于使用原列上的 GIN 索引**。也不能把向量服务降级一概视为走 trigram。

## 隔离复核

本次在两套本地 PostgreSQL 17 镜像运行以下合成探针。只应用四份相关迁移，其他表用最小替身，不是完整 Flyway 或 Part 14 压测。20 本书各 1000 块；书 1 第 300 块命中，已读上界 500，取前 5 个候选并展开同章邻片。查询为实际单书词法 Mapper 展开非空上界条件。PGroonga 环境也直接执行回退 SQL，不代表服务一定自动选择它。

| 镜像 | 词法查询 | EXPLAIN ANALYZE 观察 |
|---|---|---|
| pgvector/pgvector:pg17，pg_trgm 1.6 | retrieveLexical | uk_book_chunks_book_index 取 501 块再过滤，最终 3 行 |
| readin-postgres:pg17-pgroonga，PGroonga 4.0.6、pg_trgm 1.6 | retrieveLexical | 同样按书和位置取 501 块再过滤，最终 3 行 |
| 同上 | retrievePgroongaLexical | idx_book_chunks_content_pgroonga 命中 1 块，最终 3 行 |

三份计划均未使用内容 trigram 索引。尚未覆盖跨书、混合检索、长短中文、多租户分布、外部 SQL 和代表性长期索引统计；不能从这个小样本推断所有部署都无依赖。下次在两种隔离快照上补齐上述负载，核对 `pg_stat_user_indexes` 的统计窗口、实际计划、读写成本与去索引对照。确认无消费者及性能回退后才考虑**新增迁移**，不要移除扩展或其他表的索引。

## 复现

仓库根目录运行 PowerShell。要求镜像已缓存；禁用拉取和容器网络，不发布端口、不挂载现有卷，临时库随容器退出释放。若 Mapper 的条件结构变化，先重新核对展开的 SQL。

```powershell
$ErrorActionPreference = 'Stop'
$ddl = Get-Content -Encoding UTF8 -Raw -Path @(
  'backend/src/main/resources/db/migration/V5__create_pipeline_tables.sql',
  'backend/src/main/resources/db/migration/V21__hybrid_rag_and_spoiler_guard.sql',
  'backend/src/main/resources/db/migration/V28__pgroonga_hybrid_search.sql',
  'backend/src/main/resources/db/migration/V30__allow_nullable_chunk_embeddings.sql'
)
$setup = @'
CREATE TABLE books (id bigint, user_id bigint, PRIMARY KEY (id,user_id));
CREATE TABLE reading_notes (quote text, content text);
CREATE TABLE reading_reflections (content text);
'@
$data = @'
INSERT INTO books SELECT i, 1 FROM generate_series(1,20) i;
INSERT INTO parse_jobs (user_id,book_id,status,embedding_model)
  SELECT 1,id,'READY','fixture' FROM books;
INSERT INTO book_chunks (user_id,book_id,chunk_index,anchor_json,content,embedding_model)
  SELECT 1,id,i,'{"spineIndex":1}',md5((id*1000+i)::text) ||
    CASE WHEN i=300 AND id=1 THEN ' midnight' ELSE '' END,'fixture'
  FROM books CROSS JOIN generate_series(0,999) i;
ANALYZE;
SELECT extname, extversion FROM pg_extension;
'@
$mapper = Get-Content -Encoding UTF8 -Raw backend/src/main/java/com/readingagent/modules/pipeline/chunk/mapper/BookChunkMapper.java
$plans = @{}
foreach ($method in 'retrieveLexical','retrievePgroongaLexical') {
  $sql = $mapper.Substring(0,$mapper.IndexOf("List<BookChunk> $method("))
  $sql = $sql.Substring($sql.LastIndexOf('<script>'))
  $sql = ([xml]($sql.Substring(0,$sql.IndexOf('</script>')+9))).DocumentElement.InnerText
  $sql = $sql -replace '#\{(rawQuery|pgroongaQuery|query)\}',"'midnight'" -replace '#\{(bookId|userId)\}','1' -replace '#\{limit\}','5' -replace '#\{maxChunkIndex\}','500'
  if (!$sql -or $sql.Contains('#{')) { throw 'Unbound parameter' }
  $plans[$method] = "EXPLAIN (ANALYZE, BUFFERS, COSTS OFF, TIMING OFF) $sql;"
}
foreach ($image in 'pgvector/pgvector:pg17','readin-postgres:pg17-pgroonga') {
  $batch = @($setup) + $ddl + @($data,$plans.retrieveLexical)
  if ($image -match 'pgroonga') { $batch += $plans.retrievePgroongaLexical }
  $batch -join "`n" | docker run --pull=never --rm -i --network none --user postgres --entrypoint sh $image -ec 'initdb -D /tmp/probe -A trust --encoding=UTF8 --locale=C >/dev/null
pg_ctl -D /tmp/probe -l /tmp/probe.log -o -k/tmp -w start
psql -h /tmp -v ON_ERROR_STOP=1 -X -q'
  if ($LASTEXITCODE) { throw "Probe failed: $image" }
}
```

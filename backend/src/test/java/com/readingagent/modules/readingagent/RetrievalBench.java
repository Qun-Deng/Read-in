package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import java.util.*;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.SingleConnectionDataSource;
import static org.assertj.core.api.Assertions.assertThat;

/** All SQL, including the forced plan comparison, runs on the disposable fixture. */
record RetrievalBench(JdbcTemplate db,BookChunkMapper mapper,ObjectMapper json) {
    private static final String DISTANCE="embedding <=> (SELECT cast(? as vector))";

    void run(ObjectNode report) throws Exception {
        try (var connection=Objects.requireNonNull(db.getDataSource()).getConnection()) {
            var local=new JdbcTemplate(new SingleConnectionDataSource(connection,true));
            local.execute("SELECT setseed(0.414)");
            local.execute("SET max_parallel_workers_per_gather=0");
            local.execute("SET hnsw.ef_search=100");
            var array=report.putArray("retrieval");
            for (int n:List.of(1000,10000)) {
                long user=local.queryForObject("INSERT INTO users(username,password_hash) VALUES (?,'test') RETURNING id",
                        Long.class,"retrieval"+n);
                long book=local.queryForObject("""
                        INSERT INTO books(user_id,title,original_filename,object_key,file_hash,file_size)
                        VALUES (?,'synthetic','sample.epub',?,repeat('a',64),4000) RETURNING id
                        """,Long.class,user,"bench"+n);
                local.update("INSERT INTO parse_jobs(user_id,book_id,status,total_chunks,embedding_model) VALUES (?,?,'READY',?,'bench')",
                        user,book,n);
                local.update("""
                        INSERT INTO book_chunks(user_id,book_id,chunk_index,chapter_title,anchor_json,content,embedding_model,section_role,embedding)
                        SELECT ?,?,i,'一',jsonb_build_object('spineIndex',1,'chunkIndex',i),
                        CASE WHEN i%10=0 THEN '港口' ELSE '道路' END || repeat('阅读材料',50) || i,'bench','BODY',
                        array(SELECT (random()+i*0)::real FROM generate_series(1,1536))::vector
                        FROM generate_series(1,?) i
                        """,user,book,n);
                local.execute("ANALYZE book_chunks");
                var item=array.addObject().put("bookRows",n).put("visible",n/2);
                var queries=local.queryForList("SELECT embedding::text FROM book_chunks WHERE book_id=? ORDER BY chunk_index DESC LIMIT 22",
                        String.class,book);
                var exact=new ArrayList<Double>();
                var ann=new ArrayList<Double>();
                var hybrid=new ArrayList<Double>();
                var lexical=new ArrayList<Double>();
                int found=0,returned=0;
                String base="SELECT id FROM book_chunks WHERE user_id=? AND book_id=? AND chunk_index<=? AND section_role='BODY' ORDER BY ";
                String precise=base+"("+DISTANCE+")+0 LIMIT 5";
                String approximate=base+DISTANCE+" LIMIT 5";
                for (int i=0;i<queries.size();i++) {
                    String v=queries.get(i);
                    Object[] args={user,book,n/2,v};
                    long start=System.nanoTime();
                    var gold=local.queryForList(precise,Long.class,args);
                    double ms=millis(start);
                    // Diagnostic only: make PostgreSQL prefer the existing HNSW index.
                    local.execute("SET enable_sort=off");
                    start=System.nanoTime();
                    var hits=local.queryForList(approximate,Long.class,args);
                    double annMs=millis(start);
                    local.execute("RESET enable_sort");
                    start=System.nanoTime();
                    var text=mapper.retrievePgroongaLexical(user,book,"港口","港口",5,n/2);
                    double lexMs=millis(start);
                    start=System.nanoTime();
                    var fused=mapper.retrievePgroonga(user,book,"港口","港口",v,"bench",5,n/2);
                    double rrfMs=millis(start);
                    assertThat(text).isNotEmpty();
                    assertThat(fused).allSatisfy(hit->{
                        assertThat(hit.getBookId()).isEqualTo(book);
                        assertThat(hit.getChunkIndex()).isLessThanOrEqualTo(n/2);
                    });
                    assertThat(gold).hasSize(5);
                    if (i>=2) {
                        exact.add(ms);ann.add(annMs);lexical.add(lexMs);hybrid.add(rrfMs);
                        found+=hits.stream().filter(gold::contains).count();
                        returned+=hits.size();
                    }
                }
                item.put("queries",exact.size()).put("annRecall",found/(5.0*exact.size())).put("annReturned",returned);
                item.set("exactMs",json.valueToTree(times(exact)));
                item.set("annMs",json.valueToTree(times(ann)));
                item.set("lexicalMs",json.valueToTree(times(lexical)));
                item.set("hybridMs",json.valueToTree(times(hybrid)));
                for(var pair:Map.of("exact",precise,"ann",approximate).entrySet()) {
                    if (pair.getKey().equals("ann")) local.execute("SET enable_sort=off");
                    String plan=local.queryForObject("EXPLAIN (ANALYZE,BUFFERS,FORMAT JSON) "+pair.getValue(),
                            String.class,user,book,n/2,queries.getLast());
                    local.execute("RESET enable_sort");
                    var root=json.readTree(plan).get(0).path("Plan");
                    item.putObject(pair.getKey()+"Plan").put("hnsw",plan.contains("idx_book_chunks_embedding_hnsw"))
                            .put("sharedHits",root.path("Shared Hit Blocks").asLong())
                            .put("sharedReads",root.path("Shared Read Blocks").asLong());
                }
                System.out.println("P14 "+item);
            }
        }
    }

    private static double millis(long start) { return (System.nanoTime()-start)/1e6; }
    private static List<Double> times(List<Double> data) {
        Collections.sort(data);
        return List.of(data.get(9),data.get(18));
    }
}

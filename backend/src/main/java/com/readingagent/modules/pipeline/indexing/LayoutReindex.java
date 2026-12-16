package com.readingagent.modules.pipeline.indexing;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.pipeline.parser.EpubParserService;
import java.io.InputStream;
import java.util.ArrayList;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import com.readingagent.modules.cache.ChapterChunkCache;

/** Maintenance only. Rebuild layout without replacing IDs, citations or embeddings. */
@Service
public class LayoutReindex {
    private final JdbcTemplate db;
    private final ObjectMapper json;
    private final TransactionTemplate tx;
    private final EpubParserService parser;
    private final ChapterChunkCache cache;

    public LayoutReindex(JdbcTemplate db,ObjectMapper json,TransactionTemplate tx,
                         EpubParserService parser,ChapterChunkCache cache) {
        this.db=db;
        this.json=json;
        this.tx=tx;
        this.parser=parser;
        this.cache=cache;
    }

    public int refresh(long user,long book,InputStream source) {
        var chunks=parser.parse(source);
        var args=new ArrayList<Object[]>();
        for(var chunk:chunks) {
            try {
                args.add(new Object[]{json.writeValueAsString(chunk.anchor()),user,book,chunk.chunkIndex(),
                        chunk.content(),chunk.chapterTitle(),chunk.sectionRole().name(),chunk.anchor().spineIndex()});
            } catch(JsonProcessingException invalid) { throw new IllegalStateException(invalid); }
        }
        tx.executeWithoutResult(status->{
            int locked=db.update("""
                    UPDATE parse_jobs SET pipeline_version='v2-parent'
                    WHERE user_id=? AND book_id=? AND status='READY' AND total_chunks=?
                    """,user,book,args.size());
            if (locked!=1) throw new BusinessException(409,"没有匹配的已完成索引");
            var changed=db.batchUpdate("""
                    UPDATE book_chunks SET anchor_json=CAST(? AS jsonb)
                    WHERE user_id=? AND book_id=? AND chunk_index=? AND content=? AND chapter_title=?
                    AND section_role=? AND (anchor_json->>'spineIndex')::int=?
                    """,args);
            for (int count:changed) if (count!=1) throw new BusinessException(409,"切片已变化，不能原地重建位置");
        });
        cache.evictBook(user,book);
        return args.size();
    }
}

package com.readingagent.modules.readingagent;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.util.*;
import org.apache.ibatis.mapping.BoundSql;
import org.apache.ibatis.scripting.defaults.DefaultParameterHandler;
import org.springframework.jdbc.core.ConnectionCallback;

final class Part7Retrieval {
    static void measure(Part7Turn t, ResolvedScope scope) {
        var app = t.app;
        String question = t.input.path("question").asText().trim();
        var args = new HashMap<String,Object>();
        args.put("userId", t.user);
        args.put("bookId", scope.bookId());
        args.put("query",question);
        args.put("rawQuery",question);
        args.put("limit",5);
        args.put("maxChunkIndex",scope.maxChunkIndex());
        String q = app.lexical.isPgroongaAvailable() ? app.lexical.lexicalPassageQuery(question) : "";
        args.put("pgroongaQuery",q);
        var ranks = q.isEmpty() ? List.<Integer>of() : matches(app,"retrievePgroongaLexical",args);
        boolean fallback = ranks.isEmpty();
        if (fallback) ranks = matches(app,"retrieveLexical",args);
        var hits = UserContext.callAs(t.user, () -> app.rag.retrieve(scope.bookId(), question, 5,
                scope.maxChunkIndex(), hit -> SpoilerBoundary.visiblePassage(scope, hit)));
        var expanded = hits.stream().map(h -> h.anchor().chunkIndex()).toList();
        var eligible = ranks.stream().filter(expanded::contains).toList();
        var gold = new HashSet<Integer>();
        for (var ref : t.goal.path("evidence")) gold.add(t.ref(ref.asText()).required("chunk").asInt());
        var metrics = t.row.putObject("retrieval");
        metrics.put("engine",fallback ? "trgm" : "pgroonga");
        metrics.set("rawRanks", app.json.valueToTree(ranks));
        metrics.set("ranks", app.json.valueToTree(eligible));
        metrics.set("expanded",app.json.valueToTree(expanded));
        metrics.put("expandedChars", hits.stream().mapToInt(h -> h.content().length()).sum());
        long found = eligible.stream().distinct().filter(gold::contains).count();
        int first = eligible.stream().filter(gold::contains).mapToInt(eligible::indexOf).min().orElse(-1);
        metrics.put("hit",found > 0 ? 1 : 0).put("recall",(double)found/gold.size())
                .put("rr",first < 0 ? 0 : 1.0/(1+first));
        t.check("allGoldAt5",found==gold.size());
        t.check("scope",hits.stream().allMatch(h -> h.bookId().equals(scope.bookId())
                && h.anchor().chunkIndex() <= scope.maxChunkIndex() && "BODY".equals(h.sectionRole())));
    }

    // Query the same ranked CTE before adjacent-chunk expansion. Refuse mapper drift
    // instead of treating neighbours as direct retrieval hits.
    private static List<Integer> matches(Part7RunIT app, String method, Map<String,Object> values) {
        var config = app.sessions.getConfiguration();
        var mapped = config.getMappedStatement(BookChunkMapper.class.getName()+"."+method);
        BoundSql original = mapped.getBoundSql(values);
        String sql = original.getSql();
        int end = sql.indexOf("SELECT n.id, n.book_id");
        if (end < 0 || !sql.contains("AS match_rank")) throw new IllegalStateException("Mapper drift");
        String ranked = sql.substring(0,end)+" SELECT chunk_index FROM matches ORDER BY match_rank";
        int params = (int) ranked.chars().filter(ch -> ch=='?').count();
        var bound = new BoundSql(config,ranked,original.getParameterMappings().subList(0,params),values);
        return app.db.execute((ConnectionCallback<List<Integer>>) con -> {
            try (var st = con.prepareStatement(ranked)) {
                new DefaultParameterHandler(mapped,values,bound).setParameters(st);
                List<Integer> ids = new ArrayList<>();
                try (var rs = st.executeQuery()) { while (rs.next()) ids.add(rs.getInt(1)); }
                return ids;
            }
        });
    }
}

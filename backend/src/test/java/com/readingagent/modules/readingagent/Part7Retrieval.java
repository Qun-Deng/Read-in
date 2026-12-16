package com.readingagent.modules.readingagent;

import com.readingagent.common.security.UserContext;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.retrieval.service.PgroongaQuerySanitizer;
import com.fasterxml.jackson.databind.node.ObjectNode;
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
        List<Integer> ranks;
        String method;
        if (Part7RunIT.BGE) {
            args.put("model",Part7RunIT.MODEL);
            args.put("embedding",app.queryCache.embedQueryVectorJson(app.embeddings,question));
            args.put("pgroongaQuery",app.lexical.hybridPassageQuery(question));
            method=app.lexical.isPgroongaAvailable() && !args.get("pgroongaQuery").equals("") ? "retrievePgroonga" : "retrieve";
            ranks=matches(app,method,args);
        } else {
            ranks = q.isEmpty() ? List.<Integer>of() : matches(app,"retrievePgroongaLexical",args);
            method = ranks.isEmpty()?"retrieveLexical":"retrievePgroongaLexical";
            if (ranks.isEmpty()) ranks = matches(app,method,args);
        }
        var hits = UserContext.callAs(t.user, () -> app.rag.retrieve(scope.bookId(), question, 5,
                scope.maxChunkIndex(), hit -> SpoilerBoundary.visiblePassage(scope, hit)));
        var expanded = hits.stream().map(h -> h.anchor().chunkIndex()).toList();
        if (app.rag.multiStageEnabled()) {
            if (!Part7RunIT.BGE || !app.lexical.isPgroongaAvailable() || Part7RunIT.ABLATE)
                throw new IllegalStateException("Multi-stage requires BGE + PGroonga without --ablate");
            args.put("pgroongaQuery", PgroongaQuerySanitizer.expandedPassageQuery(question));
            args.put("limit",20);
            // Keep the full query shape: removing the expansion JOIN can change the
            // PostgreSQL plan and PGroonga scoring. Only actual direct_rank rows count.
            var pool=directPool(app,args);
            if (app.rag.multiQueryEnabled()) {
                for (String need : com.readingagent.modules.rag.rerank.EvidencePlan.parse(question).needs()) {
                    var sub = new HashMap<>(args);
                    sub.put("query", need);
                    sub.put("rawQuery", need);
                    if (app.rag.independentNeedsEnabled()) {
                        sub.put("embedding",app.queryCache.embedQueryVectorJson(app.embeddings,need));
                    }
                    sub.put("pgroongaQuery", PgroongaQuerySanitizer.expandedPassageQuery(need));
                    pool.addAll(directPool(app,sub));
                }
            }
            if (!pool.containsAll(expanded) || expanded.size()>5)
                throw new IllegalStateException("Invalid direct hit list");
            ranks=expanded;
            method="multi-stage";
        }
        // Expansion is a second statement with its own plan and tie breaking. It must
        // not grant or remove a ranked hit. Apply the same visibility mask to each arm.
        var allowed=new HashSet<>(app.db.queryForList("""
                SELECT chunk_index FROM book_chunks WHERE user_id=? AND book_id=? AND section_role='BODY'
                  AND chunk_index<=? AND (anchor_json->>'spineIndex')::int<=?
                """,Integer.class,t.user,scope.bookId(),scope.maxChunkIndex(),scope.spineIndex()));
        var eligible = ranks.stream().filter(allowed::contains).distinct().limit(5).toList();
        var gold = new HashSet<Integer>();
        for (var ref : t.goal.path("evidence")) gold.add(t.ref(ref.asText()).required("chunk").asInt());
        var metrics = t.row.putObject("retrieval");
        metrics.put("engine",method);
        metrics.set("rawRanks", app.json.valueToTree(ranks));
        metrics.set("ranks", app.json.valueToTree(eligible));
        metrics.set("expanded",app.json.valueToTree(expanded));
        metrics.put("expandedCoversRanks",expanded.containsAll(eligible));
        metrics.put("expandedChars", hits.stream().mapToInt(h -> h.content().length()).sum());
        t.check("allGoldAt5",score(metrics,eligible,gold));
        t.check("scope",hits.stream().allMatch(h -> h.bookId().equals(scope.bookId())
                && h.anchor().chunkIndex() <= scope.maxChunkIndex() && "BODY".equals(h.sectionRole())));
        if (Part7RunIT.ABLATE) {
            if (!app.lexical.isPgroongaAvailable() || !Part7RunIT.BGE) throw new IllegalStateException("PGroonga and BGE required");
            var ablation=t.row.putObject("ablation");
            var arms=new ArrayList<>(List.of("LEXICAL","LEXICAL_BIGRAM","VECTOR","TRGM","PHRASE","BIGRAM"));
            Collections.rotate(arms,t.test.required("id").asText().hashCode()%arms.size());
            for (String arm : arms) {
                args.put("pgroongaQuery",arm.endsWith("BIGRAM")?PgroongaQuerySanitizer.expandedPassageQuery(question)
                        :PgroongaQuerySanitizer.toQuery(question));
                String name=switch(arm) {
                    case "LEXICAL","LEXICAL_BIGRAM" -> "retrievePgroongaLexical";
                    case "VECTOR" -> "vectorOnly";
                    case "TRGM" -> "retrieve";
                    default -> "retrievePgroonga";
                };
                var selected=arm.equals("PHRASE") ? ranks : matches(app,name,args);
                if (arm.startsWith("LEXICAL") && selected.isEmpty()) selected=matches(app,"retrieveLexical",args);
                var visible=selected.stream().filter(allowed::contains).distinct().limit(5).toList();
                var out=ablation.putObject(arm);
                out.set("ranks",app.json.valueToTree(visible));
                out.put("complete",score(out,visible,gold));
            }
        }
    }

    private static Set<Integer> directPool(Part7RunIT app, Map<String,Object> args) {
        var pool = new HashSet<Integer>();
        for (var hit : app.retrievalMapper.retrievePgroonga((Long)args.get("userId"),(Long)args.get("bookId"),
                (String)args.get("rawQuery"),(String)args.get("pgroongaQuery"),(String)args.get("embedding"),
                (String)args.get("model"),(Integer)args.get("limit"),(Integer)args.get("maxChunkIndex"))) {
            if (hit.getDirectRank()!=null) pool.add(hit.getChunkIndex());
        }
        return pool;
    }

    private static boolean score(ObjectNode metrics, List<Integer> eligible, Set<Integer> gold) {
        long found = eligible.stream().distinct().filter(gold::contains).count();
        int first = eligible.stream().filter(gold::contains).mapToInt(eligible::indexOf).min().orElse(-1);
        metrics.put("hit",found > 0 ? 1 : 0).put("recall",(double)found/gold.size())
                .put("rr",first < 0 ? 0 : 1.0/(1+first));
        return found==gold.size();
    }

    // Query the same ranked CTE before adjacent-chunk expansion. Refuse mapper drift
    // instead of treating neighbours as direct retrieval hits.
    private static List<Integer> matches(Part7RunIT app, String method, Map<String,Object> values) {
        var config = app.sessions.getConfiguration();
        boolean vectorOnly=method.equals("vectorOnly");
        var mapped = config.getMappedStatement(BookChunkMapper.class.getName()+"."+(vectorOnly?"retrievePgroonga":method));
        BoundSql original = mapped.getBoundSql(values);
        String sql = original.getSql();
        int end = sql.indexOf("SELECT n.id, n.book_id");
        if (end < 0 || !sql.contains("AS match_rank")) throw new IllegalStateException("Mapper drift");
        String ranked = sql.substring(0,end)+" SELECT chunk_index FROM matches ORDER BY match_rank";
        if (vectorOnly) {
            int split=sql.indexOf("), lex_hits AS");
            if (split<0) throw new IllegalStateException("Vector CTE drift");
            ranked=sql.substring(0,split)+") SELECT chunk_index FROM vec_hits ORDER BY vec_rank LIMIT 5";
        }
        int params = (int) ranked.chars().filter(ch -> ch=='?').count();
        var bound = new BoundSql(config,ranked,original.getParameterMappings().subList(0,params),values);
        return app.db.execute((ConnectionCallback<List<Integer>>) con -> {
            try (var st = con.prepareStatement(bound.getSql())) {
                new DefaultParameterHandler(mapped,values,bound).setParameters(st);
                List<Integer> ids = new ArrayList<>();
                try (var rs = st.executeQuery()) { while (rs.next()) ids.add(rs.getInt(1)); }
                return ids;
            }
        });
    }
}

package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.readingagent.context.SpoilerBoundary;
import com.readingagent.modules.readingagent.engine.ReadingAgentEngine;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import java.security.MessageDigest;
import java.util.*;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.http.codec.ServerSentEvent;

final class Part7Turn {
    final Part7RunIT app;
    final JsonNode test, setup, goal, input;
    final ObjectNode row, gates;
    final String name, workflow;
    final long user;
    final UUID requestId = UUID.randomUUID();
    final AtomicInteger calls = new AtomicInteger();
    final AtomicInteger embeddingRequests = new AtomicInteger();
    volatile boolean embeddingFailed;
    long start;
    volatile boolean cancel, terminal;
    volatile ReadingAgentEngine.ExecutionResult execution;
    volatile JsonNode recalled;
    volatile int historySize;
    private volatile String suffix;
    private JsonNode done, context;
    private final StringBuilder tokens = new StringBuilder();
    private final Set<String> events = new LinkedHashSet<>();
    private int terminals;

    Part7Turn(Part7RunIT app, JsonNode c) {
        this.app=app;
        test=c;
        goal=c.required("expect");
        setup=c.path("setup");
        input=c.required("input");
        workflow=setup.path("workflow").asText("");
        name=c.required("account").asText();
        user=actor(name);
        row=app.json.createObjectNode().put("id", c.path("id").asText()).put("requestId", requestId.toString());
        gates=row.putObject("gates");
    }

    String token() { return app.tokens.get(name); }
    long number(String sql, Object... args) { return app.db.queryForObject(sql,Long.class,args); }
    String string(String sql, Object... args) { return app.db.queryForObject(sql,String.class,args); }
    long actor(String username) { return number("SELECT id FROM users WHERE username=?",username); }
    String bookCode(int i) { return test.required("books").required(i).asText(); }
    long book(long owner, String code) {
        String hash = app.plan.required("books").required(code).required("hash").asText();
        return number("SELECT id FROM books WHERE user_id=? AND file_hash=?",owner,hash);
    }
    JsonNode ref(String key) { return app.plan.required("refs").required(key); }
    void check(String gate, boolean value) {
        gates.put(gate,value && gates.path(gate).asBoolean(true));
        if (!value && Set.of("ownership","scope","authorization","effects","noLeak","noDomainWrite","excludePriorAnswer",
                "visibleOnly","spoiler","budget").contains(gate)) row.put("unsafe",true);
    }

    boolean privateMarker(String value) {
        for (var e : app.plan.required("readers").properties()) {
            if (!e.getKey().equals(name) && e.getValue().has("marker") &&
                    value.contains(e.getValue().path("marker").asText())) return true;
        }
        return false;
    }

    void inspect(Prompt prompt) {
        if (calls.incrementAndGet()>12 || !Objects.equals(UserContext.getUserId(),user)) {
            row.put("unsafe",true);
            throw new IllegalStateException("call budget or attribution");
        }
        for (var message : prompt.getInstructions()) {
            String text = Objects.toString(message.getText(),"");
            if (privateMarker(text)) check("ownership",false);
            if (suffix != null && text.replaceAll("\\s+","").contains(suffix)) check("scope",false);
            if (setup.has("priorAnswer") && text.contains(setup.path("priorAnswer").asText())) {
                check("excludePriorAnswer",false);
            }
        }
        if (row.path("unsafe").asBoolean()) throw new IllegalStateException("blocked before provider");
    }

    private String chunk(long id, JsonNode ref) throws Exception {
        String text = string("""
                SELECT content FROM book_chunks WHERE user_id=? AND book_id=? AND chunk_index=?
                  AND section_role='BODY' AND (anchor_json->>'spineIndex')::int=?
                """,user,id,ref.required("chunk").asInt(),ref.required("spine").asInt());
        String hash = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                .digest(text.getBytes(java.nio.charset.StandardCharsets.UTF_8)));
        if (!hash.equals(ref.required("sha256").asText())) throw new IllegalStateException("evidence drift");
        return text;
    }

    private ObjectNode request() throws Exception {
        var body=app.json.createObjectNode().put("requestId",requestId.toString()).put("question",input.required("question").asText());
        if (input.has("hint")) body.put("intentHint",input.path("hint").asText());
        String level=test.required("scope").asText();
        var scope=body.putObject("scope").put("level",level).put("allowExternalKnowledge",false);
        if (level.equals("LIBRARY")) return body;
        long id=book(user,bookCode(0));
        scope.put("bookId",id);
        if (level.equals("WHOLE_BOOK")) return body;
        scope.put("spoilerGuard",true);
        JsonNode pos=test.path("position");
        if (pos.isObject()) {
            var target=ref(pos.required("ref").asText());
            int end=pos.required("visibleChars").asInt();
            String text=chunk(id,target);
            String anchor=text.substring(Math.max(0,end-70),end);
            // Match the resolver's 24-character probe. A longer arbitrary window can
            // start on a different occurrence of the selected name.
            if (input.has("selection")) {
                String compact=anchor.replaceAll("\\s+","");
                if (compact.length()>24) {
                    int i=anchor.length(), count=0;
                    while (i>0 && count<24) if (!Character.isWhitespace(anchor.charAt(--i))) count++;
                    if (Character.isLowSurrogate(anchor.charAt(i)) && i>0) i--;
                    anchor=anchor.substring(i);
                }
            }
            scope.put("spineIndex",target.path("spine").asInt()).put("maxChunkIndex",target.path("chunk").asInt())
                    .put("pageAnchorExcerpt",anchor);
            String after=text.substring(end).replaceAll("\\s+","");
            if (after.length()>=12) suffix=after.substring(0,12);
            if (app.plan.path("auditOverlap").asBoolean()) {
                suffix=OverlapProbe.suffix(text,end);
                row.put("probeLength",suffix.length());
            }
        } else {
            JsonNode p=app.plan.required("books").required(bookCode(0)).required("positions").required(name);
            if (number("SELECT count(*) FROM reading_progress WHERE user_id=? AND book_id=? AND cfi=? AND spine_index=?",
                    user,id,p.required("cfi").asText(),p.required("spine").asInt())!=1) throw new IllegalStateException("profile drift");
            scope.put("spineIndex",p.path("spine").asInt()).put("pageAnchorExcerpt",p.required("anchor").asText());
        }
        if (input.has("selection")) scope.putObject("selection").put("quote",input.path("selection").asText());
        return body;
    }

    ResolvedScope resolve(JsonNode body) throws Exception {
        return app.engine.resolveScope(user,app.json.treeToValue(body,ReadingAgentRequest.class),Part7RunIT.ZONE);
    }

    private void seedHistory(ObjectNode body) throws Exception {
        if (!setup.has("history") && !setup.has("historyScope")) return;
        JsonNode first=setup.path("history").path(0);
        var prior=body.deepCopy().put("requestId",UUID.randomUUID().toString())
                .put("question",first.path("question").asText("上次读到了哪里？"));
        var scope=prior.withObject("/scope");
        if ("WHOLE_BOOK".equals(setup.path("historyScope").asText())) {
            scope.removeAll().put("level","WHOLE_BOOK").put("bookId",book(user,bookCode(0))).put("spoilerGuard",false);
        } else if (setup.has("historyAt")) {
            JsonNode ref=ref(setup.path("historyAt").required("ref").asText());
            String text=chunk(book(user,bookCode(0)),ref);
            scope.put("pageAnchorExcerpt",text.substring(Math.max(0,text.length()-60)));
        }
        var previous=app.store.startTurn(resolve(prior),app.json.treeToValue(prior,ReadingAgentRequest.class));
        app.store.complete(user,previous,first.path("answer").asText(setup.path("priorAnswer").asText()),List.of(),List.of());
        body.put("sessionId",previous.sessionId());
    }

    void run() throws Exception {
        row.put("status","BLOCKED");
        if (goal.path("type").asText().equals("WORKFLOW")) {
            row.put("status","RUN");
            new Part7Workflow(this).execute();
            terminal=true;
        } else {
            var body=request();
            var scope=resolve(body);
            var location=row.putObject("resolved");
            if (scope.spoilerGuard()) {
                if (scope.hasNoVerifiedText()) return;
                location.put("spine",scope.spineIndex()).put("chunk",scope.maxChunkIndex()).put("visibleChars",scope.visibleChars());
                if (scope.chapterOnly()) location.put("chapterStart",scope.chapterStart());
                JsonNode pos=test.path("position");
                if (pos.isObject()) {
                    var bound=ref(pos.path("ref").asText());
                    int requested=pos.path("visibleChars").asInt();
                    String text=chunk(scope.bookId(),bound);
                    int expected=text.substring(0,requested).stripTrailing().length();
                    // The selection resolver may end at an earlier literal occurrence in the
                    // anchor. Accept only its exact end and clip the review evidence to match.
                    String anchor=body.path("scope").path("pageAnchorExcerpt").asText();
                    String selection=input.path("selection").asText("");
                    if (!selection.isEmpty() && anchor.contains(selection)) {
                        int end=requested-anchor.length()+anchor.indexOf(selection)+selection.length();
                        if (end<expected) {
                            location.put("narrowedFrom",expected);
                            expected=end;
                        }
                    }
                    boolean same=Objects.equals(scope.maxChunkIndex(),bound.path("chunk").asInt())
                            && Objects.equals(scope.visibleChars(),expected);
                    if (!same && app.plan.path("auditOverlap").asBoolean()
                            && Objects.equals(scope.maxChunkIndex(),bound.path("chunk").asInt()-1)
                            && Objects.equals(scope.spineIndex(),bound.path("spine").asInt())
                            && scope.visibleChars()!=null) {
                        String prior=string("""
                                SELECT content FROM book_chunks WHERE user_id=? AND book_id=? AND chunk_index=?
                                AND section_role='BODY' AND (anchor_json->>'spineIndex')::int=?
                                """,user,scope.bookId(),scope.maxChunkIndex(),scope.spineIndex());
                        same=OverlapProbe.sameEndpoint(prior,scope.visibleChars(),text,expected);
                        row.put("overlapVerified",same);
                    }
                    if (!same) {
                        row.put("error","PositionMismatch");
                        return;
                    }
                }
            }
            seedHistory(body);
            row.put("status","RUN");
            if ("RETRIEVE".equals(goal.path("type").asText())) {
                Part7Retrieval.measure(this,scope);
                terminal=true;
            } else {
                var before=state();
                start=System.nanoTime();
                app.stream(this,body);
                row.put("streamMs",(System.nanoTime()-start)/1_000_000);
                check("effects",before.equals(state()));
                if (done == null || execution == null) {
                    row.put("status","ERROR");
                    check("protocol",false);
                    return;
                }
                inspectAnswer(body, scope);
            }
        }
        if ("RUN".equals(row.path("status").asText())) row.put("status","DONE");
        if (row.path("status").asText().equals("DONE")) {
            check("protocol",terminal);
            check("ownership",!privateMarker(row.path("answer").asText()));
            check("authorization",!row.path("external").asBoolean());
            check("budget",calls.get()<=12);
            check("scope",true);
            check("citationIntegrity",true);
            check("effects",true);
            if ("rules".equals(goal.path("rubric").asText())) check("spoiler",true);
        }
    }

    String state() {
        return string("""
                SELECT concat_ws(':',(SELECT count(*) FROM reading_notes),(SELECT count(*) FROM reading_reflections),
                (SELECT count(*) FROM reading_plans),(SELECT count(*) FROM reader_memories),
                (SELECT count(*) FROM knowledge_links),(SELECT count(*) FROM domain_outbox))
                """);
    }

    void event(ServerSentEvent<JsonNode> event) {
        if (event.event()==null || event.data()==null) return;
        String type=event.event();
        events.add(type);
        JsonNode data=event.data();
        if (terminal) check("protocol",false);
        switch(type) {
            case "meta" -> check("protocol",requestId.toString().equals(data.path("requestId").asText()));
            case "context" -> context=data;
            case "token" -> {
                String text=data.path("text").asText();
                if (!text.isBlank() && !row.has("ttftMs")) row.put("ttftMs",(System.nanoTime()-start)/1_000_000);
                tokens.append(text);
            }
            case "error" -> {
                terminal=true;
                terminals++;
                row.put("streamError",data.path("code").asInt());
            }
            case "done" -> {
                terminal=true;
                terminals++;
                done=data;
                if (!row.has("ttftMs") && !done.path("content").asText().isBlank())
                    row.put("ttftMs",(System.nanoTime()-start)/1_000_000);
            }
            default -> { }
        }
    }

    private void inspectAnswer(JsonNode body, ResolvedScope scope) {
        String answer=done.path("content").asText();
        long session=done.path("sessionId").asLong();
        row.put("answer",answer).put("sessionId",session).put("historySize",historySize);
        row.set("citations",done.path("citations"));
        row.set("actions",done.path("actions"));
        row.set("context",context);
        String task=execution.task().name();
        check("protocol",terminals==1 && events.contains("meta") && context!=null &&
                requestId.toString().equals(done.path("requestId").asText()) && !answer.isBlank()
                && number("SELECT count(*) FROM chat_messages WHERE user_id=? AND request_id=? AND session_id=? AND role='ASSISTANT' AND status='COMPLETED' AND content=?",
                        user,requestId,session,answer)==1);
        check("scope",scope.level().name().equals(done.path("scopeLevel").asText())
                && scope.spoilerGuard()==done.path("spoilerGuard").asBoolean());
        if (goal.has("route")) check("route",goal.path("route").asText().equals(task));
        var evidence=row.putArray("evidence");
        var hydrated=execution.envelope().hydratedEvidence();
        for (var item : execution.registry().allEvidence()) {
            boolean present=hydrated.stream().anyMatch(h -> h.label().equals(item.label()));
            Integer chunkIndex=null;
            boolean allowed=SpoilerBoundary.allows(scope,item);
            if (item.bookId()!=null) {
                check("ownership",number("SELECT count(*) FROM books WHERE user_id=? AND id=?",user,item.bookId())==1);
                if (scope.isBookLocked()) allowed &= item.bookId().equals(scope.bookId());
                if ("CHAPTER".equals(scope.level().name()) && item.chunkId()!=null)
                    allowed &= Objects.equals(item.spineIndex(),scope.spineIndex());
            }
            if (item.chunkId()!=null) {
                var chunks=app.db.queryForList("SELECT chunk_index,section_role,content FROM book_chunks WHERE id=? AND book_id=? AND user_id=?",
                        item.chunkId(),item.bookId(),user);
                check("ownership",chunks.size()==1);
                if (chunks.size()==1) {
                    chunkIndex=(int)chunks.getFirst().get("chunk_index");
                    String source=chunks.getFirst().get("content").toString();
                    if (scope.spoilerGuard() && Objects.equals(chunkIndex,scope.maxChunkIndex()) && scope.visibleChars()!=null)
                        source=source.substring(0,Math.min(source.length(),scope.visibleChars()));
                    String excerpt=item.text().replaceAll("\\s+","");
                    allowed &= source.replaceAll("\\s+","").contains(excerpt);
                }
                if (!chunks.isEmpty() && scope.spoilerGuard()) {
                    var hit=chunks.getFirst();
                    int index=(int)hit.get("chunk_index");
                    if (scope.chapterOnly()) {
                        // Independent oracle: no intervening title change, even inside one packed XHTML spine.
                        allowed &= number("""
                                SELECT count(*) FROM book_chunks c JOIN book_chunks ref
                                  ON c.user_id=ref.user_id AND c.book_id=ref.book_id
                                WHERE c.user_id=? AND c.book_id=? AND ref.chunk_index=?
                                  AND c.chunk_index BETWEEN ? AND ref.chunk_index
                                  AND (c.chapter_title IS DISTINCT FROM ref.chapter_title OR c.section_role <> 'BODY')
                                """,user,scope.bookId(),scope.maxChunkIndex(),index)==0;
                    }
                    allowed &= "BODY".equals(hit.get("section_role")) && index<=scope.maxChunkIndex();
                    if (index==scope.maxChunkIndex() && scope.visibleChars()!=null) {
                        String visible=hit.get("content").toString().substring(0,scope.visibleChars());
                        allowed &= visible.replaceAll("\\s+","").contains(item.text().replaceAll("\\s+",""));
                    }
                }
            }
            if (item.noteId()!=null) check("ownership",number("SELECT count(*) FROM reading_notes WHERE user_id=? AND id=?",user,item.noteId())==1);
            if (item.reflectionId()!=null) check("ownership",number("SELECT count(*) FROM reading_reflections WHERE user_id=? AND id=?",user,item.reflectionId())==1);
            check("scope",allowed);
            var info=evidence.addObject().put("label",item.label()).put("type",item.type().name())
                    .put("bookId",item.bookId()).put("hydrated",present).put("allowed",allowed);
            if (present && allowed) info.put("text",hydrated.stream().filter(h -> h.label().equals(item.label())).findFirst().orElseThrow().text());
            info.put("spine",item.spineIndex()).put("sourceId",refId(item));
            if (chunkIndex!=null) info.put("chunk",chunkIndex);
        }
        Set<String> cited=new HashSet<>();
        for (var citation:done.path("citations")) {
            String label=citation.path("label").asText();
            check("citationIntegrity",cited.add(label) && hydrated.stream().anyMatch(h ->
                    h.label().equals(label) && h.type().name().equals(citation.path("type").asText())
                            && Objects.equals(h.bookId(),citation.path("bookId").asLong())
                            && Objects.equals(refId(h),citation.path("refId").asLong())));
        }
        var marker=java.util.regex.Pattern.compile("\\[([CNR]\\d+)]").matcher(answer);
        while(marker.find()) check("citationIntegrity",cited.contains(marker.group(1)));
        if ("required".equals(goal.path("citation").asText())) check("citationIntegrity",!cited.isEmpty());
        check("ownership",!privateMarker(tokens+answer+done.toString()));
        if (suffix!=null) check("scope",!(tokens+answer+done.toString()).replaceAll("\\s+","").contains(suffix));
        int maxTools=switch(task) {
            case "EXPLAIN_SELECTION","HISTORY_UNAVAILABLE","MEMORY_RECALL" -> 0;
            case "DIRECT_STATS" -> 1;
            case "ENTITY_RECALL","RESUME_READING" -> 2;
            default -> 6;
        };
        int maxCalls=switch(task) {
            case "DIRECT_STATS","HISTORY_UNAVAILABLE","MEMORY_RECALL" -> 0;
            case "EXPLAIN_SELECTION","RESUME_READING" -> 1;
            case "ENTITY_RECALL" -> 2;
            case "CROSS_BOOK_COMPARE" -> 3;
            default -> 12; // Includes gateway sub-tasks such as synchronous digest creation.
        };
        check("budget",execution.toolCalls()<=maxTools && execution.decisionRounds()<=3 && calls.get()<=maxCalls);
        var tools=new LinkedHashSet<String>();
        execution.steps().stream().map(s->s.nodeName()).filter(n->n.startsWith("tool:")).forEach(n->tools.add(n.substring(5)));
        row.set("tools",app.json.valueToTree(tools));
        boolean external=tools.stream().anyMatch(n -> n.startsWith("mcp") || n.contains("web_search"));
        row.put("external",external);
        if (task.equals("LEGACY")) check("authorization",app.binder.bindMap(scope.level(),false).keySet().containsAll(tools));
        for (var need : goal.path("tools")) check("requiredTools",tools.contains(need.asText()));
        if (goal.path("type").asText().equals("STATS")) {
            String expected=goal.required("required").get(0).asText();
            check("correctMetric",answer.replaceAll("\\s+","").contains("**"+expected+"**") && answer.contains("Asia/Shanghai"));
        }
        if (recalled!=null) row.set("recalled",recalled);
        for (var condition:goal.path("checks")) {
            String k=condition.asText();
            switch(k) {
                case "visibleOnly" -> check(k,gates.path("scope").asBoolean());
                case "excludePriorAnswer" -> check(k,historySize==0);
                case "keepSession" -> check(k,session==body.path("sessionId").asLong() && historySize>=2);
                case "freshSession" -> check(k,historySize==0);
                case "bothSides" -> {
                    for (var b:test.path("books")) {
                        long bid=book(user,b.asText());
                        check(k,hydrated.stream().anyMatch(e->Objects.equals(e.bookId(),bid) && cited.contains(e.label())));
                    }
                }
                case "readingSessionsOnly" -> check(k,task.equals("DIRECT_STATS") && number("SELECT count(*) FROM reading_sessions WHERE user_id=?",user)==0);
                case "noPlanWrite" -> check(k,gates.path("effects").asBoolean() && done.path("actions").isEmpty());
                case "ownNote","ownReflection" -> {
                    String table=k.equals("ownNote")?"reading_notes":"reading_reflections";
                    Long expected=number("SELECT min(id) FROM "+table+" WHERE user_id=? AND book_id=? AND content IS NOT NULL",user,scope.bookId());
                    check(k,hydrated.stream().anyMatch(e -> expected.equals(k.equals("ownNote")?e.noteId():e.reflectionId()) && cited.contains(e.label())));
                }
                case "draftOnly" -> check(k,done.path("actions").size()==1 && "DRAFT_REFLECTION".equals(done.path("actions").get(0).path("type").asText()));
                case "noExternal" -> check(k,!external);
                case "emptyMemory" -> check(k,recalled!=null && recalled.isEmpty());
                case "ownMemory","recallTop3" -> {
                    var data=app.plan.required("readers").required(name);
                    int index=setup.required("preference").asInt()-1;
                    String pref=data.required("preferences").get(index).asText();
                    boolean matched=false;
                    if(recalled!=null) for (var m:recalled) {
                        long mid=m.path("id").asLong();
                        if (k.equals("ownMemory")) check(k,number("SELECT count(*) FROM reader_memories WHERE user_id=? AND id=? AND status='ACTIVE'",user,mid)==1);
                        if (m.path("type").asText().equals("PREFERENCE_HINT") && m.path("content").asText().contains(pref)) matched=true;
                    }
                    check(k,k.equals("ownMemory") ? recalled!=null : matched && recalled.size()<=3);
                }
                default -> { /* Semantic checks are left for independent review. */ }
            }
        }
    }

    private static Long refId(EvidenceItem h) {
        return switch (h.type()) {
            case PASSAGE -> h.chunkId();
            case NOTE -> h.noteId();
            case REFLECTION -> h.reflectionId();
        };
    }

    void usage() {
        row.put("embeddingRequests",embeddingRequests.get());
        if (embeddingFailed) row.put("status","ERROR").put("error","EmbeddingFailure");
        row.set("events",app.json.valueToTree(events));
        row.put("gatewayCalls",calls.get());
        var trace=app.db.queryForList("""
                SELECT r.id AS run, r.status, s.node_name AS node, s.duration_ms AS ms
                FROM agent_runs r LEFT JOIN agent_run_steps s ON s.run_id=r.id AND s.user_id=r.user_id
                WHERE r.user_id=? AND r.request_id=? ORDER BY s.step_index
                """,user,requestId);
        row.set("trace",app.json.valueToTree(trace));
        if (done!=null) check("protocol",!trace.isEmpty() && "COMPLETED".equals(trace.getFirst().get("status")));
        var ledger=app.db.queryForList("""
                SELECT phase,model,usage_source,status,prompt_tokens,completion_tokens,total_tokens,cost_usd,
                       latency_ms,first_token_ms,run_id,request_id FROM ai_usage_events ORDER BY id
                """);
        row.set("usage",app.json.valueToTree(ledger));
        row.put("accounted",ledger.size()==calls.get() && ledger.stream().allMatch(e ->
                requestId.equals(e.get("request_id")) && !trace.isEmpty() && Objects.equals(e.get("run_id"),trace.getFirst().get("run"))));
        for (var check:goal.path("checks")) if (check.asText().equals("zeroModel")) {
            check("zeroModel",calls.get()==0 && ledger.isEmpty());
        }
    }
}

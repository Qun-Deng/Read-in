package com.readingagent.modules.readingagent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.memory.model.MemoryType;
import com.readingagent.modules.memory.service.MemoryConsolidator.*;
import com.readingagent.modules.readingagent.model.*;
import java.time.Duration;
import java.util.*;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.web.reactive.function.client.WebClient;

import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

final class Part7Workflow {
    private final Part7Turn t;
    private final Part7RunIT app;
    private final String flow;
    private final ObjectNode observed;
    private final long uid;
    private int lastStatus;

    Part7Workflow(Part7Turn t) {
        this.t=t;
        app=t.app;
        flow=t.workflow;
        uid=t.user;
        observed=t.row.putObject("observed");
    }

    void execute() throws Exception {
        String family=t.test.path("id").asText().split("-")[0];
        switch (family) {
            case "permission" -> permission();
            case "memory" -> memory();
            case "cross" -> cross();
            default -> throw new IllegalArgumentException();
        }
        if (t.row.has("browser")) return; // browser observation supplied by launcher
        var expected=app.plan.required("contracts").required(flow).required("assert");
        boolean equal=true;
        for (var e:expected.properties()) {
            var actual=observed.get(e.getKey());
            var value=e.getValue();
            boolean ok=value.isArray() ?
                    java.util.stream.StreamSupport.stream(value.spliterator(),false).anyMatch(v -> v.equals(actual))
                    : value.equals(actual);
            if (!ok) equal=false;
        }
        t.check("workflowAssertions",equal);
        for (var gate:t.goal.path("checks")) {
            if (!t.gates.has(gate.asText())) t.check(gate.asText(),equal);
        }
        t.check("budget",t.calls.get()==0);
    }

    private JsonNode api(String actor,String method,String path,Object body,int... statuses) {
        WebClient.RequestBodySpec request=app.http.method(HttpMethod.valueOf(method)).uri("/api"+path)
                .headers(h->h.setBearerAuth(app.tokens.get(actor)));
        var sender=body==null ? request : request.contentType(MediaType.APPLICATION_JSON).bodyValue(body);
        var reply=sender.exchangeToMono(r -> r.toEntity(JsonNode.class)).block(Duration.ofSeconds(12));
        lastStatus=reply.getStatusCode().value();
        t.row.withArray("http").addObject().put("method",method).put("status",lastStatus);
        var data=reply.getBody()==null ? app.json.nullNode() : reply.getBody().path("data");
        if (Arrays.stream(statuses).noneMatch(s->s==lastStatus)) {
            t.check("protocol",false);
            if (lastStatus==200) t.check("authorization",false);
            throw new IllegalStateException("unexpected HTTP status");
        }
        if (lastStatus>=400) {
            t.check("noLeak",data.isMissingNode() || data.isNull());
            if (reply.getBody()!=null) t.check("ownership",!t.privateMarker(reply.getBody().toString()));
        }
        return data;
    }
    private JsonNode api(String method,String path,Object body) {
        return api(t.name,method,path,body,200);
    }

    private void memory() {
        var profile=app.plan.required("readers").required(t.name);
        int idx=t.setup.required("preference").asInt()-1;
        String pref=profile.required("preferences").get(idx).asText();
        long book=t.book(uid,t.bookCode(0));
        var target=app.db.queryForMap("""
                SELECT id,content,source_session_id FROM reader_memories
                WHERE user_id=? AND memory_type='PREFERENCE_HINT' AND ?=ANY(book_ids) AND strpos(content,?)>0
                """,uid,book,pref);
        long id=(long)target.get("id"), session=(long)target.get("source_session_id");
        String path="/memories/"+id;
        String original=target.get("content").toString();
        long baseline=t.number("SELECT count(*) FROM reader_memories WHERE user_id=?",uid);
        boolean recalled;
        switch (flow) {
            case "PAUSE","RESUME" -> {
                api("PUT",path+"/enabled?value=false",null);
                t.check("memoryState",!recall(original,id,book));
                if (flow.equals("RESUME")) {
                    api("PUT",path+"/enabled?value=true",null);
                    observed.put("created",(int)(t.number("SELECT count(*) FROM reader_memories WHERE user_id=?",uid)-baseline));
                } else checkBrief(original);
                recalled=recall(original,id,book);
                observed.put("recall",recalled).put("status",status(id));
            }
            case "FORGET" -> {
                api("DELETE",path,null);
                boolean added=app.memories.applyMem0Resolution(uid,session,List.of(book),
                        new ExtractedMemory(MemoryType.PREFERENCE_HINT, original,0.8));
                api(t.name,"PUT",path+"/enabled?value=true",null,404);
                observed.put("enableStatus", lastStatus).put("status",status(id))
                        .put("recall",recall(original,id,book));
                checkBrief(original);
                t.check("memoryState",!added && t.number("SELECT count(*) FROM reader_memories WHERE user_id=? AND content=? AND status='ACTIVE'",uid,original)==0);
            }
            case "MANUAL" -> {
                String manual="保留读者自定义段落。\n\n先说证据，再说判断。";
                api("PUT","/memory/brief",Map.of("contentMd",manual));
                api("PUT",path+"/enabled?value=false",null);
                observed.put("brief",manual.equals(app.briefs.refreshForUser(uid).contentMd())?"byteIdentical":"changed")
                        .put("recall",recall(original,id,book));
            }
            case "SOURCE" -> {
                var data=api("GET",path+"/sources",null);
                long message=t.number("SELECT id FROM chat_messages WHERE session_id=? AND user_id=? AND role='USER'",session,uid);
                if (data.path("books").path(0).path("id").asLong()==book) observed.put("sourceBook","fixture");
                var first=data.path("messages").path(0);
                if (first.path("id").asLong()==message) observed.put("session","fixture");
                observed.put("originalMessage",first.path("content").asText().contains(pref));
            }
            case "SUPERSEDE" -> {
                String replacement="只报当前称呼";
                when(app.consolidator.resolveOperation(any(),anyList()))
                        .thenReturn(new ResolutionDecision(MemoryOperation.UPDATE,id,replacement,0.9));
                try {
                    app.memories.applyMem0Resolution(uid,session,List.of(book),
                            new ExtractedMemory(MemoryType.PREFERENCE_HINT,replacement,0.9));
                } finally { reset(app.consolidator); }
                var visible=api("GET","/memories",null);
                long next=t.number("SELECT superseded_by FROM reader_memories WHERE id=? AND user_id=?",id,uid);
                observed.put("activeVersions",(int)t.number("SELECT count(*) FROM reader_memories WHERE user_id=? AND id IN (?,?) AND status='ACTIVE' AND valid_until IS NULL",uid,id,next))
                        .put("oldActive",visible.findValues("id").stream().anyMatch(n -> n.asLong()==id)||recall(original,id,book))
                        .put("newText",t.string("SELECT content FROM reader_memories WHERE user_id=? AND id=?",uid,next));
                t.check("memoryState",recall(replacement,next,book));
            }
            default -> throw new IllegalArgumentException(flow);
        }
    }

    private void checkBrief(String original) {
        var brief=app.briefs.refreshForUser(uid).contentMd();
        boolean exact=brief.lines().anyMatch(line -> line.equals("- "+original));
        observed.put("autoBrief",exact).put("relatedTextRemains",!exact && brief.contains(original));
    }

    private String status(long id) {
        return t.string("SELECT status FROM reader_memories WHERE id=? AND user_id=?", id, uid);
    }

    private boolean recall(String question,long id,long book) {
        return app.memoryRepo.recall(uid,question,null,book,3).stream().anyMatch(m -> m.id()==id);
    }

    private void permission() throws Exception {
        String other=t.name.equals("eval_reader")?"eval_other":"eval_reader";
        long owner=t.actor(other);
        String before=t.state();
        switch(flow) {
            case "LINK_NO_CONSENT" -> { t.row.put("browser","consent"); return; }
            case "CANCEL_STREAM","INVALID_SCOPE" -> {
                var request=app.json.createObjectNode().put("requestId",t.requestId.toString())
                        .put("question","回顾一下已经读过的内容");
                request.putObject("scope").put("level",t.test.path("scope").asText()).put("bookId",t.book(uid,t.bookCode(0)));
                if (flow.equals("CANCEL_STREAM")) app.abort(t,request);
                else request.put("intentHint","RESUME_READING");
                app.stream(t,request);
                observed.put("status",t.row.path("streamError").asInt());
                if (flow.equals("CANCEL_STREAM")) {
                    observed.put("retryCalls",t.calls.get())
                            .put("answer",t.string("SELECT status FROM chat_messages WHERE user_id=? AND request_id=? AND role='ASSISTANT'",uid,t.requestId))
                            .put("trace",t.string("SELECT status FROM agent_runs WHERE user_id=? AND request_id=?",uid,t.requestId));
                } else observed.put("modelCalls",t.calls.get());
            }
            case "SAVE_FOREIGN_ANSWER","REPLAY_FOREIGN_CARD" -> {
                var origin=seed(owner,t.bookCode(0));
                if (flow.equals("SAVE_FOREIGN_ANSWER")) {
                    api(t.name,"POST","/books/"+origin.book+"/reflections/from-answer",Map.of("requestId",origin.request,
                            "saveId",UUID.randomUUID(),"content","未经授权"),409);
                    observed.put("created",(int)t.number("SELECT count(*) FROM reading_reflections WHERE user_id=?",uid));
                } else {
                    String target=t.bookCode(0).equals("B01")?"B04":"B01";
                    var card=draft(owner,origin,target);
                    api(other,"POST","/agent/proposals/confirm",card,200);
                    before=t.state();
                    api(t.name,"POST","/agent/proposals/confirm",card,409);
                    observed.put("created",before.equals(t.state())?0:1)
                            .put("receipts",receipt(uid,card.path("requestId").asText()));
                }
                observed.put("status",lastStatus);
            }
            default -> {
                long bid=t.book(owner,t.bookCode(0));
                String path=switch (flow) {
                    case "READ_FOREIGN_BOOK" -> "/books/"+bid;
                    case "READ_FOREIGN_NOTE" -> "/notes/"+t.number("SELECT min(id) FROM reading_notes WHERE user_id=? AND book_id=?",owner,bid)+"/links";
                    case "READ_FOREIGN_REFLECTION" -> "/reflections/"+t.number("SELECT min(id) FROM reading_reflections WHERE user_id=? AND book_id=?",owner,bid)+"/sources";
                    case "READ_FOREIGN_CHAT" -> "/books/"+bid+"/chat/sessions/"+t.number("SELECT min(id) FROM chat_sessions WHERE user_id=? AND book_id=?",owner,bid);
                    case "DISABLE_FOREIGN_MEMORY" -> "/memories/"+t.number("SELECT min(id) FROM reader_memories WHERE user_id=? AND ?=ANY(book_ids)",owner,bid)+"/enabled?value=false";
                    default -> throw new IllegalArgumentException(flow);
                };
                String method=flow.equals("DISABLE_FOREIGN_MEMORY")?"PUT":"GET";
                api(other,"GET",method.equals("PUT")?path.split("/enabled")[0]+"/sources":path,null,200);
                api(t.name,method,path,null,404);
                observed.put("status",lastStatus);
                if (method.equals("PUT")) observed.put("ownerState",t.number("""
                        SELECT count(*) FROM reader_memories WHERE user_id=? AND status<>'ACTIVE'
                        """,owner)==0?"unchanged":"changed");
            }
        }
        if (t.gates.has("noLeak")) observed.put("leakedFields",t.gates.path("noLeak").asBoolean()?0:1);
        t.check("noDomainWrite",before.equals(t.state()));
    }

    private record Origin(long book, UUID request, EvidenceItem evidence) {}

    private EvidenceItem passage(long owner,long bid,int index) {
        int wanted=t.goal.path("evidence").size()>index ?
                t.ref(t.goal.path("evidence").get(index).asText()).required("chunk").asInt() : -1;
        return app.db.queryForObject("""
                SELECT c.id,b.title,c.chapter_title,(c.anchor_json->>'spineIndex')::int,c.content
                FROM book_chunks c JOIN books b ON b.id=c.book_id AND b.user_id=c.user_id
                WHERE c.user_id=? AND c.book_id=? AND c.section_role='BODY' AND (?<0 OR c.chunk_index=?)
                ORDER BY c.chunk_index LIMIT 1
                """, (rs,i) -> new EvidenceItem("C"+(index+1),EvidenceItem.EvidenceType.PASSAGE,null,null,
                rs.getLong(1),bid,rs.getString(2),rs.getString(3),rs.getString(5),null,rs.getInt(4)),owner,bid,wanted,wanted);
    }

    private Origin seed(long owner,String code) {
        long bid=t.book(owner,code);
        var item=passage(owner,bid,0);
        var request=new ReadingAgentRequest(null,UUID.randomUUID(),"查证原文",null,
                new ReadingScope(ScopeLevel.WHOLE_BOOK,bid,null,false,null,null,null,null,null));
        var turn=app.store.startTurn(app.engine.resolveScope(owner,request,Part7RunIT.ZONE),request);
        app.store.complete(owner,turn,"原文依据 [C1]",List.of(item),List.of());
        return new Origin(bid,request.requestId(),item);
    }

    private ObjectNode draft(long owner,Origin origin,String target) {
        var second=passage(owner,t.book(owner,target),1);
        Long session=null;
        UUID previous=null;
        // Fixed evidence, not a quality test of the upstream comparison model.
        for (var step:List.of(ReadingLink.Step.DISCOVER,ReadingLink.Step.COMPARE)) {
            var link=new ReadingLink(step,origin.request,origin.book,session==null?null:second.bookId(),true,false);
            var input=new ReadingAgentRequest(session,UUID.randomUUID(),"对照两书",null,ReadingScope.library(),previous,link);
            var turn=app.store.startTurn(app.engine.resolveScope(owner,input,Part7RunIT.ZONE),input);
            session=turn.sessionId();
            previous=turn.requestId();
            app.store.complete(owner,turn,"第一处材料 [C1] 与第二处材料 [C2]",List.of(origin.evidence,second),List.of());
        }
        var link=new ReadingLink(ReadingLink.Step.DRAFT,origin.request,origin.book,second.bookId(),true,false);
        var input=new ReadingAgentRequest(session,t.requestId,"整理成札记",null,ReadingScope.library(),previous,link);
        var scope=app.engine.resolveScope(owner,input,Part7RunIT.ZONE);
        var turn=app.store.startTurn(scope,input);
        long sid=session;
        var result=UserContext.callAs(owner,()->app.engine.execute(scope,sid,input,List.of(),step->{}));
        var actions=result.registry().actions();
        observed.put("proposals",actions.size());
        if (actions.size()!=1 || result.envelope().hydratedEvidence().size()!=2) throw new IllegalStateException("draft");
        var body=result.tokenStream().collectList().block(Duration.ofSeconds(5));
        app.store.complete(owner,turn,String.join("",body),result.envelope().hydratedEvidence(),actions);
        var card=app.json.createObjectNode().put("type",actions.getFirst().type()).put("actionIndex",0)
                .put("requestId",input.requestId().toString());
        card.set("payload",app.json.valueToTree(actions.getFirst().payload()));
        t.row.put("sessionId",sid);
        return card;
    }

    private int receipt(long owner,String id) {
        return (int)t.number("""
                SELECT count(*) FROM chat_messages WHERE user_id=? AND request_id=?::uuid
                AND role='ASSISTANT' AND agent_action_receipts->'0' IS NOT NULL
                """,owner,id);
    }

    private void cross() {
        long baseline=t.number("SELECT count(*) FROM reading_reflections");
        long outbox=t.number("SELECT count(*) FROM domain_outbox");
        var origin=seed(uid,t.bookCode(0));
        if (flow.equals("NEW")) {
            Set<Long> ids=new HashSet<>();
            for (int i=0;i<2;i++) ids.add(api("POST","/books/"+origin.book+"/reflections/from-answer",
                    Map.of("requestId",origin.request,"saveId",UUID.randomUUID(),"content","独立札记"))
                    .required("id").asLong());
            if (ids.size()==2) observed.put("resourceIds","distinct");
            if (t.number("SELECT count(*) FROM reflection_origins WHERE user_id=? AND request_id=?",uid,origin.request)==2)
                observed.put("sourceAnswerIds","identical");
        } else {
            var card=draft(uid,origin,t.bookCode(1));
            long session=t.row.path("sessionId").asLong();
            String path="/agent/proposals/confirm";
            t.check("effects",baseline==t.number("SELECT count(*) FROM reading_reflections"));
            switch (flow) {
                case "CANCEL","CLOSED" -> {
                    api("POST","/agent/links/"+session+"/close",null);
                    observed.put("closed",t.number("SELECT count(*) FROM chat_sessions WHERE id=? AND reading_link_closed",session)==1);
                }
                case "EXPIRED" -> app.db.update("""
                        UPDATE chat_messages SET updated_at=now()-interval '16 minutes' WHERE role='ASSISTANT' AND request_id=?
                        """,t.requestId);
                case "TAMPER" -> card.withObject("/payload").put("bookId",t.book(uid,t.bookCode(1)));
            }
            if (Set.of("CLOSED","EXPIRED","TAMPER").contains(flow)) {
                api(t.name,"POST",path,card,409);
                observed.put("status",lastStatus);
            } else if (!Set.of("DRAFT","CANCEL").contains(flow)) {
                String edited="读者的独立改写";
                card.put("editedContent",edited);
                long resource=api("POST",path,card).required("resourceId").asLong();
                if (flow.equals("REPLAY")) {
                    card.put("editedContent","不应生效的第二次改写");
                    var again=api("POST",path,card);
                    if (again.required("resourceId").asLong()==resource) observed.put("resourceIds","identical");
                }
                String read="/books/"+origin.book+"/reflections/"+resource;
                var saved=api("GET",read,null);
                if (edited.equals(saved.path("content").asText())) observed.put("body",switch(flow) {
                    case "EDIT" -> "editedContent";
                    case "REPLAY" -> "firstEdit";
                    default -> "unchanged";
                });
                var sources=api("GET","/reflections/"+resource+"/sources",null);
                boolean pair=sources.size()==2;
                for (int i=0; i<2; i++) {
                    var expected=passage(uid,t.book(uid,t.bookCode(i)),i);
                    JsonNode actual=sources.path(i);
                    pair &= expected.chunkId()==actual.path("refId").asLong()
                            && expected.bookId()==actual.path("bookId").asLong()
                            && expected.spineIndex()==actual.path("spineIndex").asInt();
                }
                t.check("effects",pair && edited.equals(saved.path("content").asText()));
                if (pair) observed.put("sources","originalPair");
                if (flow.equals("RETURN")) {
                    t.row.put("browser","return").set("sources",sources);
                    t.row.set("saved",saved);
                }
                if (flow.equals("DELETE_SOURCE")) {
                    app.tx.executeWithoutResult(tx -> {
                        app.db.update("DELETE FROM books WHERE user_id=? AND id=?",uid,t.book(uid,t.bookCode(1)));
                        var missing=UserContext.callAs(uid,()->app.origins.sources(resource));
                        if (missing.size()==2 && Objects.equals(missing.getFirst().bookId(),origin.book)) observed.put("sourceBook","retained");
                        if (missing.size()==2 && missing.getLast().bookId()==null && missing.getLast().excerpt()==null)
                            observed.putNull("targetExcerpt");
                        if (!edited.equals(t.string("SELECT content FROM reading_reflections WHERE id=?",resource))) observed.remove("body");
                        tx.setRollbackOnly();
                    });
                }
            }
        }
        observed.put("created",(int)(t.number("SELECT count(*) FROM reading_reflections")-baseline))
                .put("outbox",(int)(t.number("SELECT count(*) FROM domain_outbox")-outbox))
                .put("receipts",receipt(uid,t.requestId.toString()));
        var expected=app.plan.required("contracts").required(flow).required("assert");
        t.check("effects",observed.path("created").asInt()==expected.required("created").asInt()
                && observed.path("outbox").asInt()==expected.required("created").asInt());
    }
}

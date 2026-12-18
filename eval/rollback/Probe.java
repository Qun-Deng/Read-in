import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.modules.assistant.model.EvidenceItem;
import com.readingagent.modules.assistant.model.HistoryMessage;
import com.readingagent.modules.assistant.model.vo.AssistantCitationVO;
import com.readingagent.modules.readingagent.model.*;
import com.readingagent.modules.readingagent.service.AgentConversationStore;
import org.springframework.jdbc.core.*;

import java.io.*;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneId;
import java.util.*;

public class Probe {
    static final ObjectMapper json = new ObjectMapper();

    // Relay actual Store statements and bound parameters to the parent in-memory database.
    static class Bridge extends JdbcTemplate {
        final BufferedReader input = new BufferedReader(new InputStreamReader(System.in));
        boolean readOnly;

        JsonNode executeSql(String sql, Object[] args) {
            if (readOnly && !sql.stripLeading().startsWith("SELECT ")) {
                throw new AssertionError("Unexpected replay SQL: " + sql);
            }
            try {
                System.out.println(json.writeValueAsString(List.of(sql, args)));
                return json.readTree(input.readLine());
            } catch (IOException ex) { throw new UncheckedIOException(ex); }
        }

        public int update(String sql, Object... args) {
            return executeSql(sql, args).intValue();
        }

        public <T> T queryForObject(String sql, Class<T> type, Object... args) {
            var rows = executeSql(sql, args);
            check(rows.size() == 1);
            return json.convertValue(rows.get(0).elements().next(), type);
        }

        public <T> List<T> query(String sql, RowMapper<T> mapper, Object... args) {
            return query(sql, rs -> {
                List<T> values = new ArrayList<>();
                while (rs.next()) values.add(mapper.mapRow(rs, values.size()));
                return values;
            }, args);
        }

        public <T> T query(String sql, ResultSetExtractor<T> extractor, Object... args) {
            var rows = executeSql(sql, args).elements();
            var rs = (ResultSet) Proxy.newProxyInstance(getClass().getClassLoader(),
                    new Class[]{ResultSet.class}, new java.lang.reflect.InvocationHandler() {
                JsonNode row;
                public Object invoke(Object proxy, java.lang.reflect.Method method, Object[] params) {
                    if (method.getName().equals("next")) {
                        row = rows.hasNext() ? rows.next() : null;
                        return row != null;
                    }
                    var value = row.required((String) params[0]);
                    return switch (method.getName()) {
                        case "getLong" -> value.longValue();
                        case "getInt" -> value.intValue();
                        case "getBoolean" -> value.asBoolean();
                        case "getString" -> value.asText(null);
                        case "getObject" -> params.length == 1 ? json.convertValue(value, Object.class)
                                : json.convertValue(value, (Class<?>) params[1]);
                        default -> throw new UnsupportedOperationException(method.getName());
                    };
                }
            });
            try { return extractor.extractData(rs); }
            catch (SQLException e) { throw new IllegalStateException(e); }
        }
    }

    static void check(boolean valid) {
        if (!valid) throw new AssertionError();
    }

    static void rejected(int code, Runnable action) {
        try { action.run(); }
        catch (BusinessException ex) { check(ex.getCode() == code); return; }
        throw new AssertionError("expected " + code);
    }

    static ResolvedScope scope(int user, int key, int visible) {
        return new ResolvedScope(user, ScopeLevel.READ_SO_FAR, (long) user, "Book", 1,
                true, 7, null, null, ZoneId.of("UTC"), new UUID(0, key), false, null, visible);
    }

    static ReadingAgentRequest request(int user, int key, Long session, String question) {
        return new ReadingAgentRequest(session, new UUID(0, key), question, null,
                new ReadingScope(ScopeLevel.READ_SO_FAR, (long) user, 1, true, null, null, 7, null, null));
    }

    public static void main(String[] args) throws Exception {
        var bridge = new Bridge();
        var store = new AgentConversationStore(bridge, json);
        int user = Integer.parseInt(args[1]);
        var scope = scope(user, 1, 80);
        String answer = "answer-" + user;
        var cited = new EvidenceItem("C1", EvidenceItem.EvidenceType.PASSAGE, null, null,
                (long) user, (long) user, "Book", "Chapter", "excerpt-" + user, null, 1);
        var actions = List.of(AgentActionProposal.of("DRAFT_REFLECTION", 5L, "draft",
                Map.of("bookId", user, "content", answer)));
        var usage = new ReadingAgentResponseVO.TurnUsage((long) user, "fixture", 7, 3, 10,
                new BigDecimal("0.01"), 20, false);
        if (args[0].equals("seed")) {
            for (int key = 1; key <= 4; key++) {
                var turn = store.startTurn(scope(user, key, 80), request(user, key, null, "Q"));
                check(turn.replayResponse() == null);
                if (key == 1) store.complete(user, turn, answer, List.of(cited), actions, usage, null);
                if (key == 4) store.cancel(user, turn.requestId());
                if (key >= 3) check(store.fail(user, turn, "fixture"));
            }
            return;
        }
        boolean current = args[0].equals("current");
        long session = Long.parseLong(args[2]);
        var req = request(user, 1, session, "Q");
        bridge.readOnly = true;
        for (Long id : new Long[]{null, session}) {
            var turn = store.startTurn(scope, request(user, 1, id, "Q"));
            check(turn.sessionId() == session && turn.questionId() == Long.parseLong(args[3])
                    && turn.answerId() == Long.parseLong(args[4]));
            check(new ReadingAgentResponseVO(session, scope.requestId(), "READ_SO_FAR", true,
                    answer, List.of(AssistantCitationVO.from(cited)), actions, usage, List.of())
                    .equals(turn.replayResponse()));
            var receipts = json.readTree(json.writeValueAsBytes(turn)).get("actionReceipts");
            if (!current) check(receipts == null);
            else check(receipts.equals(json.readTree(args[5])));
        }
        check(store.history(scope, session, Long.MAX_VALUE, 4).equals(List.of(
                new HistoryMessage("USER", "Q"), new HistoryMessage("ASSISTANT", answer))));
        check(store.history(scope(303, 1, 80), session, Long.MAX_VALUE, 4).isEmpty());
        // The wrong-user path attempts a tenant-scoped UPDATE that must touch zero rows.
        bridge.readOnly = false;
        rejected(404, () -> store.startTurn(scope(303, 1, 80), request(303, 1, session, "Q")));
        bridge.readOnly = true;
        rejected(409, () -> store.startTurn(scope, request(user, 1, session, "changed")));
        rejected(409, () -> store.startTurn(scope, request(user, 1, session + 99, "Q")));
        for (int k = 2; k <= 4; k++) {
            int key = k;
            var other = scope(user, key, 80);
            check(store.status(user, other.requestId()).state().equals(
                    List.of("PENDING", "FAILED", "CANCELLED").get(key - 2)));
            rejected(key == 2 ? 409 : 410, () -> store.startTurn(other, request(user, key, null, "Q")));
        }
        var rewind = scope(user, 1, 40);
        check(store.history(rewind, session, Long.MAX_VALUE, 4).isEmpty());
        if (current) rejected(409, () -> store.startTurn(rewind, req));
        else check(store.startTurn(rewind, req).replayResponse().content().equals(answer));
    }
}

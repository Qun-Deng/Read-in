package com.readingagent.modules.plan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.PlanRankerInput;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.ranking.PlanRanker;
import com.readingagent.modules.plan.replan.ReplanExplainer;
import com.readingagent.modules.plan.replan.PlanReplanService;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.MockMvcPrint;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "plan.replan.schedule.enabled=false")
@AutoConfigureMockMvc(print = MockMvcPrint.NONE)
@Testcontainers
@Transactional
class PlanProposalApiIntegrationTest {
    private static final String MODEL = "test-model";
    private static final String VECTOR = "[" + String.join(",", Collections.nCopies(1536, "0")) + "]";
    private static final LocalDate START = LocalDate.of(2026, 12, 7);

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        String secret = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("jwt.secret", () -> secret);
    }

    @MockitoBean PlanRanker ranker;
    @MockitoBean ReplanExplainer replanExplainer;
    @Autowired MockMvc mvc;
    @Autowired ObjectMapper json;
    @Autowired JdbcTemplate jdbc;
    @Autowired ReadingPlanStore planStore;
    @Autowired PlanReplanService replanService;

    @Test
    void createsIdempotentInitialProposalAndConfirmsItForOwnerOnly() throws Exception {
        AuthenticatedUser owner = registerAndLogin("plan_api_owner");
        AuthenticatedUser other = registerAndLogin("plan_api_other");
        long reading = seedBook(owner.id(), "Reading book", "READING");
        long selectedUnread = seedBook(owner.id(), "Selected unread", "UNREAD");
        long unselectedUnread = seedBook(owner.id(), "Unselected unread", "UNREAD");
        long finished = seedBook(owner.id(), "Finished book", "FINISHED");
        long foreign = seedBook(other.id(), "Foreign book", "READING");
        seedReadyOutline(owner.id(), reading, 1);
        seedReadyOutline(owner.id(), selectedUnread, null);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(selectedUnread, reading, unselectedUnread, finished, foreign),
                PlanIntensity.LIGHT));
        UUID requestId = UUID.randomUUID();
        String body = proposalBody(requestId, 20);

        var created = mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.draft.estimated").value(true))
                .andExpect(jsonPath("$.data.draft.rankedBookIds[0]").value(reading))
                .andExpect(jsonPath("$.data.draft.rankedBookIds[1]").value(selectedUnread))
                .andExpect(jsonPath("$.data.draft.items.length()").value(2))
                .andExpect(jsonPath("$.data.draft.items[0].startChapterTitle").value("Chapter one"))
                .andExpect(jsonPath("$.data.draft.items[0].endChapterTitle").value("Chapter one"))
                .andReturn();
        long proposalId = json.readTree(created.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();

        ArgumentCaptor<PlanRankerInput> rankingInput = ArgumentCaptor.forClass(PlanRankerInput.class);
        verify(ranker).rank(rankingInput.capture());
        assertThat(rankingInput.getValue().books())
                .extracting(PlanRankerInput.CandidateBook::bookId)
                .containsExactly(reading, selectedUnread);
        assertThat(rankingInput.getValue().books()).noneMatch(
                book -> book.bookId() == unselectedUnread
                        || book.bookId() == finished
                        || book.bookId() == foreign);

        mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(proposalId));
        verify(ranker, times(1)).rank(any());
        mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(proposalBody(requestId, 30)))
                .andExpect(status().isConflict());

        mvc.perform(get("/api/plans/proposals/{id}", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/plans/proposals/{id}/confirm", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/plans/proposals/{id}/reject", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
        var confirmed = mvc.perform(post("/api/plans/proposals/{id}/confirm", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(1))
                .andExpect(jsonPath("$.data.status").value("ACTIVE"))
                .andExpect(jsonPath("$.data.items.length()").value(2))
                .andReturn();
        long planId = json.readTree(confirmed.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        mvc.perform(post("/api/plans/proposals/{id}/confirm", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(planId));
        mvc.perform(get("/api/plans/active")
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(planId))
                .andExpect(jsonPath("$.data.items[0].startChapterTitle").value("Chapter one"))
                .andExpect(jsonPath("$.data.items[0].endChapterTitle").value("Chapter one"));
        mvc.perform(get("/api/plans/{id}", planId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/plans/active")
                        .header(HttpHeaders.AUTHORIZATION, bearer(other)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data").doesNotExist());
        assertThat(count("reading_plans")).isEqualTo(1);
        assertThat(count("reading_plan_items")).isEqualTo(2);
    }

    @Test
    void rejectionIsIdempotentAndExpirationIsEnforcedLazily() throws Exception {
        AuthenticatedUser user = registerAndLogin("plan_api_terminal");
        long book = seedBook(user.id(), "Terminal book", "READING");
        seedReadyOutline(user.id(), book, 1);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(book), PlanIntensity.BALANCED));

        long rejectedId = createProposal(user, UUID.randomUUID());
        mvc.perform(post("/api/plans/proposals/{id}/reject", rejectedId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        mvc.perform(post("/api/plans/proposals/{id}/reject", rejectedId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("REJECTED"));
        mvc.perform(post("/api/plans/proposals/{id}/confirm", rejectedId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isConflict());

        long expiredId = createProposal(user, UUID.randomUUID());
        jdbc.update("""
                UPDATE reading_plan_proposals
                SET created_at = now() - interval '2 hours', expires_at = now() - interval '1 hour'
                WHERE user_id = ? AND id = ?
                """, user.id(), expiredId);
        mvc.perform(get("/api/plans/proposals/{id}", expiredId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("EXPIRED"));
        mvc.perform(post("/api/plans/proposals/{id}/confirm", expiredId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isConflict());
        assertThat(count("reading_plans")).isZero();
    }

    @Test
    void confirmationRevalidatesChunkRangesAndLeavesProposalPendingOnFailure() throws Exception {
        AuthenticatedUser user = registerAndLogin("plan_api_chunks");
        long book = seedBook(user.id(), "Disappearing range", "READING");
        seedReadyOutline(user.id(), book, 1);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(book), PlanIntensity.BALANCED));
        long proposalId = createProposal(user, UUID.randomUUID());

        jdbc.update("DELETE FROM book_chunks WHERE user_id = ? AND book_id = ?", user.id(), book);
        mvc.perform(post("/api/plans/proposals/{id}/confirm", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isConflict());
        mvc.perform(get("/api/plans/proposals/{id}", proposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("PENDING"));
        assertThat(count("reading_plans")).isZero();
    }

    @Test
    void exposesTheLimitAndDoesNotSilentlySkipAnUnparsedReadingBook() throws Exception {
        AuthenticatedUser user = registerAndLogin("plan_pending");
        long ready = seedBook(user.id(), "Ready", "READING");
        seedReadyOutline(user.id(), ready, 1);
        seedBook(user.id(), "Pending", "READING");
        mvc.perform(get("/api/plans/book-limit").header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data").value(10));
        mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(proposalBody(UUID.randomUUID(), 20)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("《Pending》尚未解析完成，暂时不能生成计划"));
        verify(ranker, never()).rank(any());
    }

    @Test
    void rejectsPlanningWithoutEligibleBooksBeforeCallingTheModel() throws Exception {
        AuthenticatedUser user = registerAndLogin("plan_api_empty");
        seedBook(user.id(), "Unselected unread", "UNREAD");

        mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(proposalBody(UUID.randomUUID(), 20)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(
                        "No eligible READING or selected UNREAD books with parsed chapters"));
        verify(ranker, never()).rank(any());
    }

    @Test
    void replansOnlyFutureItemsAndEnforcesTheBasePlanVersionAtConfirmation() throws Exception {
        AuthenticatedUser user = registerAndLogin("plan_api_replan");
        long firstBook = seedBook(user.id(), "Hard book", "READING");
        long secondBook = seedBook(user.id(), "Light book", "READING");
        LocalDate evaluationDate = LocalDate.now();
        LocalDate start = evaluationDate.minusDays(2);
        seedReadyOutline(user.id(), firstBook, 1, 100, 250);
        seedReadyOutline(user.id(), secondBook, 1, 10, 250);
        long basePlanId = createActivePlan(user.id(), firstBook, secondBook, start);
        seedSession(user.id(), firstBook, start, 5);
        when(replanExplainer.explain(any())).thenReturn(
                "Hard book 的实际投入持续低于计划，因此未来每日目标已下调。");

        UUID requestId = UUID.randomUUID();
        var created = mvc.perform(post("/api/plans/replan-proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("requestId", requestId))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.kind").value("REPLAN"))
                .andExpect(jsonPath("$.data.status").value("PENDING"))
                .andExpect(jsonPath("$.data.basePlanId").value(basePlanId))
                .andExpect(jsonPath("$.data.basePlanVersion").value(1))
                .andExpect(jsonPath("$.data.input.preservedItemCount").value(3))
                .andExpect(jsonPath("$.data.input.adjustments[0].bookId").value(firstBook))
                .andExpect(jsonPath("$.data.input.adjustments[0].futureDailyMinuteCap").value(14))
                .andExpect(jsonPath("$.data.draft.diff.basePlanVersion").value(1))
                .andExpect(jsonPath("$.data.draft.diff.preservedPastItemCount").value(3))
                .andExpect(jsonPath("$.data.draft.diff.changes.length()").isNotEmpty())
                .andReturn();
        long firstProposalId = json.readTree(created.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        verify(replanExplainer, times(1)).explain(any());

        UserContext.setUserId(user.id());
        var scheduled = replanService.evaluateScheduled();
        UserContext.clear();
        assertThat(scheduled.id()).isEqualTo(firstProposalId);
        verify(replanExplainer, times(1)).explain(any());

        jdbc.update("""
                UPDATE reading_sessions SET duration_seconds = 600
                WHERE user_id = ? AND book_id = ? AND read_date = ?
                """, user.id(), firstBook, start);
        var secondResponse = mvc.perform(post("/api/plans/replan-proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of(
                                "requestId", UUID.randomUUID()))))
                .andExpect(status().isOk())
                .andReturn();
        long secondProposalId = json.readTree(secondResponse.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
        assertThat(secondProposalId).isNotEqualTo(firstProposalId);
        verify(replanExplainer, times(2)).explain(any());

        mvc.perform(post("/api/plans/proposals/{id}/confirm", firstProposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.version").value(2))
                .andExpect(jsonPath("$.data.startDate").value(start.toString()))
                .andExpect(jsonPath("$.data.endDate").value(start.plusDays(6).toString()))
                .andExpect(jsonPath("$.data.items.length()").isNotEmpty());
        assertThat(jdbc.queryForObject(
                "SELECT status FROM reading_plans WHERE id = ?",
                String.class, basePlanId)).isEqualTo("SUPERSEDED");
        mvc.perform(post("/api/plans/proposals/{id}/confirm", secondProposalId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(user)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value("Base plan version is no longer active"));
    }

    @Test
    void updatesOnlyOwnedItemsInTheActivePlanVersion() throws Exception {
        AuthenticatedUser owner = registerAndLogin("plan_item_owner");
        AuthenticatedUser other = registerAndLogin("plan_item_other");
        long firstBook = seedBook(owner.id(), "Plan item one", "READING");
        long secondBook = seedBook(owner.id(), "Plan item two", "READING");
        LocalDate start = LocalDate.now();
        long planId = createActivePlan(owner.id(), firstBook, secondBook, start);
        Long itemId = jdbc.queryForObject("""
                SELECT id FROM reading_plan_items
                WHERE user_id = ? AND plan_id = ?
                ORDER BY scheduled_date, position LIMIT 1
                """, Long.class, owner.id(), planId);

        mvc.perform(patch("/api/plan-items/{id}", itemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "COMPLETED"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.id").value(itemId))
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));
        mvc.perform(patch("/api/plan-items/{id}", itemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "COMPLETED"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.status").value("COMPLETED"));
        mvc.perform(patch("/api/plan-items/{id}", itemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(other))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "SKIPPED"))))
                .andExpect(status().isNotFound());
        mvc.perform(patch("/api/plan-items/{id}", itemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "UNKNOWN"))))
                .andExpect(status().isBadRequest());
        mvc.perform(patch("/api/plan-items/{id}", 9_999_999)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "SKIPPED"))))
                .andExpect(status().isNotFound());

        jdbc.update("""
                UPDATE reading_plans SET status = 'SUPERSEDED'
                WHERE user_id = ? AND id = ?
                """, owner.id(), planId);
        mvc.perform(patch("/api/plan-items/{id}", itemId)
                        .header(HttpHeaders.AUTHORIZATION, bearer(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("status", "SKIPPED"))))
                .andExpect(status().isConflict());
        assertThat(jdbc.queryForObject("""
                SELECT status FROM reading_plan_items WHERE user_id = ? AND id = ?
                """, String.class, owner.id(), itemId)).isEqualTo("COMPLETED");
    }

    private long createProposal(AuthenticatedUser user, UUID requestId) throws Exception {
        var response = mvc.perform(post("/api/plans/proposals")
                        .header(HttpHeaders.AUTHORIZATION, bearer(user))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(proposalBody(requestId, 20)))
                .andExpect(status().isOk())
                .andReturn();
        return json.readTree(response.getResponse().getContentAsByteArray())
                .path("data").path("id").asLong();
    }

    private String proposalBody(UUID requestId, int dailyMinutes) throws Exception {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("requestId", requestId);
        body.put("startDate", START);
        body.put("days", 7);
        body.put("dailyMinutes", dailyMinutes);
        body.put("selectedBookIds", selectedUnreadIds());
        return json.writeValueAsString(body);
    }

    private List<Long> selectedUnreadIds() {
        return jdbc.queryForList("""
                SELECT id FROM books WHERE reading_status = 'UNREAD' AND title = 'Selected unread'
                """, Long.class);
    }

    private long seedBook(long userId, String title, String status) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash, file_size, reading_status
                ) VALUES (?, ?, ?, ?, ?, 1024, ?) RETURNING id
                """, Long.class, userId, title, title + ".epub", "books/" + userId + "/" + key,
                key + key, status);
    }

    private void seedReadyOutline(long userId, long bookId, Integer spineIndex) throws Exception {
        seedReadyOutline(userId, bookId, spineIndex, 1, 2500);
    }

    private void seedReadyOutline(
            long userId, long bookId, Integer spineIndex, int chunks, int chunkCharacters)
            throws Exception {
        jdbc.update("""
                INSERT INTO parse_jobs (
                    user_id, book_id, status, total_chunks, embedding_model, pipeline_version
                ) VALUES (?, ?, 'READY', ?, ?, 'test-v1')
                """, userId, bookId, chunks, MODEL);
        for (int chunkIndex = 0; chunkIndex < chunks; chunkIndex++) {
            String content = String.valueOf((char) ('a' + (chunkIndex % 26)))
                    .repeat(chunkCharacters);
            SourceAnchor anchor = new SourceAnchor(
                    "Chapter one", 1, chunkIndex, content);
            jdbc.update("""
                    INSERT INTO book_chunks (
                        user_id, book_id, chunk_index, chapter_title, anchor_json,
                        content, embedding, embedding_model
                    ) VALUES (?, ?, ?, 'Chapter one', CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                    """, userId, bookId, chunkIndex, json.writeValueAsString(anchor),
                    content, VECTOR, MODEL);
        }
        if (spineIndex != null) {
            jdbc.update("""
                    INSERT INTO reading_progress (
                        user_id, book_id, cfi, progress_percent, spine_index, client_updated_at
                    ) VALUES (?, ?, 'epubcfi(/6/2)', 20, ?, ?)
                    """, userId, bookId, spineIndex, OffsetDateTime.now(ZoneOffset.UTC));
        }
    }

    private long createActivePlan(long userId, long firstBook, long secondBook, LocalDate start)
            throws Exception {
        UserContext.setUserId(userId);
        PlanProposal proposal = planStore.savePending(new PlanProposal.Pending(
                UUID.randomUUID(),
                null,
                PlanProposal.Kind.INITIAL,
                null,
                null,
                "{\"startDate\":\"" + start + "\",\"days\":7,\"dailyMinutes\":20,"
                        + "\"selectedBookIds\":[]}",
                "{}",
                "Seed plan",
                OffsetDateTime.now(ZoneOffset.UTC).plusHours(1)));
        planStore.saveConfirmedVersion(proposal.id(), start, start.plusDays(6), 20, List.of(
                slot(firstBook, start, 1, 20),
                slot(firstBook, start.plusDays(1), 1, 20),
                slot(secondBook, start.plusDays(2), 1, 20),
                slot(firstBook, start.plusDays(3), 1, 10),
                slot(secondBook, start.plusDays(3), 2, 10),
                slot(firstBook, start.plusDays(4), 1, 20)));
        long planId = planStore.active().id();
        UserContext.clear();
        return planId;
    }

    private ReadingPlanItem.Slot slot(
            long bookId, LocalDate date, int position, int minutes) {
        return new ReadingPlanItem.Slot(
                bookId, date, 1, position - 1, 1, position, minutes, position);
    }

    private void seedSession(long userId, long bookId, LocalDate date, int minutes) {
        LocalDateTime local = date.atTime(9, 0);
        OffsetDateTime startedAt = local.atOffset(ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO reading_sessions (
                    user_id, book_id, client_session_id, started_at, read_date,
                    local_started_at, duration_seconds
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, userId, bookId, UUID.randomUUID(), startedAt, date, local, minutes * 60);
    }

    private long count(String table) {
        return jdbc.queryForObject("SELECT COUNT(*) FROM " + table, Long.class);
    }

    private AuthenticatedUser registerAndLogin(String prefix) throws Exception {
        String username = "pa_" + prefix.substring(0, Math.min(prefix.length(), 8))
                + "_" + UUID.randomUUID().toString().substring(0, 4);
        String request = json.writeValueAsString(Map.of(
                "username", username,
                "password", "password123"));
        mvc.perform(post("/api/auth/register")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk());
        var response = mvc.perform(post("/api/auth/login")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(request))
                .andExpect(status().isOk())
                .andReturn();
        var data = json.readTree(response.getResponse().getContentAsByteArray()).path("data");
        return new AuthenticatedUser(data.path("userId").asLong(), data.path("token").asText());
    }

    private String bearer(AuthenticatedUser user) {
        return "Bearer " + user.token();
    }

    private record AuthenticatedUser(long id, String token) {
    }
}

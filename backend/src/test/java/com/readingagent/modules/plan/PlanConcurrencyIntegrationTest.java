package com.readingagent.modules.plan;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.PlanIntensity;
import com.readingagent.modules.plan.model.PlanRankingResponse;
import com.readingagent.modules.plan.model.dto.CreatePlanProposalRequest;
import com.readingagent.modules.plan.model.vo.PlanProposalVO;
import com.readingagent.modules.plan.model.vo.ReadingPlanVO;
import com.readingagent.modules.plan.ranking.PlanRanker;
import com.readingagent.modules.plan.service.PlanProposalService;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@SpringBootTest(properties = "plan.replan.schedule.enabled=false")
@Testcontainers
class PlanConcurrencyIntegrationTest {
    private static final String MODEL = "test-model";
    private static final String VECTOR = "[" + String.join(",", Collections.nCopies(1536, "0")) + "]";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        String secret = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("jwt.secret", () -> secret);
    }

    @MockitoBean PlanRanker ranker;
    @Autowired PlanProposalService proposals;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @AfterEach
    void clearContext() {
        UserContext.clear();
    }

    @Test
    void concurrentConfirmationOfDifferentInitialProposalsCreatesOneActiveVersion()
            throws Exception {
        long user = seedUser("race");
        long book = seedBook(user, "Race book");
        seedReadyOutline(user, book);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(book), PlanIntensity.BALANCED));
        long first = createProposal(user);
        long second = createProposal(user);

        List<ConfirmationAttempt> attempts = confirmConcurrently(user, List.of(first, second));

        assertThat(attempts).filteredOn(attempt -> attempt.planId() != null).hasSize(1);
        assertThat(attempts).filteredOn(attempt -> attempt.errorCode() != null).hasSize(1);
        assertThat(attempts.stream()
                .map(ConfirmationAttempt::errorCode)
                .filter(java.util.Objects::nonNull)
                .toList()).containsExactly(409);
        assertThat(planCount(user)).isEqualTo(1);
        assertThat(activePlanCount(user)).isEqualTo(1);
        assertThat(proposalCount(user, "CONFIRMED")).isEqualTo(1);
        assertThat(proposalCount(user, "PENDING")).isEqualTo(1);
    }

    @Test
    void concurrentConfirmationOfTheSameProposalIsIdempotent() throws Exception {
        long user = seedUser("same");
        long book = seedBook(user, "Same proposal");
        seedReadyOutline(user, book);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(book), PlanIntensity.BALANCED));
        long proposal = createProposal(user);

        List<ConfirmationAttempt> attempts = confirmConcurrently(user, List.of(proposal, proposal));

        assertThat(attempts).allSatisfy(attempt -> {
            assertThat(attempt.errorCode()).isNull();
            assertThat(attempt.planId()).isNotNull();
        });
        assertThat(attempts).extracting(ConfirmationAttempt::planId)
                .containsOnly(attempts.getFirst().planId());
        assertThat(planCount(user)).isEqualTo(1);
        assertThat(activePlanCount(user)).isEqualTo(1);
        assertThat(proposalCount(user, "CONFIRMED")).isEqualTo(1);
    }

    @Test
    void confirmationRejectsTamperedForeignBookAndMissingChunk() throws Exception {
        long owner = seedUser("tamper");
        long other = seedUser("foreign");
        long book = seedBook(owner, "Owned book");
        long foreignBook = seedBook(other, "Foreign book");
        seedReadyOutline(owner, book);
        seedReadyOutline(other, foreignBook);
        when(ranker.rank(any())).thenReturn(new PlanRankingResponse(
                List.of(book), PlanIntensity.BALANCED));
        long proposal = createProposal(owner);
        String originalDraft = draftJson(owner, proposal);

        ObjectNode foreignDraft = (ObjectNode) json.readTree(originalDraft);
        ((ObjectNode) ((ArrayNode) foreignDraft.path("items")).get(0))
                .put("bookId", foreignBook);
        updateDraft(owner, proposal, foreignDraft);
        UserContext.setUserId(owner);
        assertBusinessCode(409, () -> proposals.confirm(proposal));

        ObjectNode missingChunk = (ObjectNode) json.readTree(originalDraft);
        ((ObjectNode) ((ArrayNode) missingChunk.path("items")).get(0))
                .put("endChunkIndex", 9999);
        updateDraft(owner, proposal, missingChunk);
        UserContext.setUserId(owner);
        assertBusinessCode(409, () -> proposals.confirm(proposal));

        assertThat(planCount(owner)).isZero();
        assertThat(proposalCount(owner, "PENDING")).isEqualTo(1);
    }

    @Test
    void modelTimeoutLeavesNoProposalOrPlan() throws Exception {
        long user = seedUser("timeout");
        long book = seedBook(user, "Timeout book");
        seedReadyOutline(user, book);
        when(ranker.rank(any()))
                .thenThrow(new BusinessException(504, "Plan ranking timed out"));

        UserContext.setUserId(user);
        assertBusinessCode(504, () -> proposals.create(request()));

        assertThat(proposalCount(user, "PENDING")).isZero();
        assertThat(planCount(user)).isZero();
    }

    private List<ConfirmationAttempt> confirmConcurrently(long userId, List<Long> proposalIds)
            throws Exception {
        CountDownLatch ready = new CountDownLatch(proposalIds.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<ConfirmationAttempt>> futures = new ArrayList<>();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            for (Long proposalId : proposalIds) {
                futures.add(executor.submit(() -> {
                    UserContext.setUserId(userId);
                    ready.countDown();
                    start.await(5, TimeUnit.SECONDS);
                    try {
                        ReadingPlanVO plan = proposals.confirm(proposalId);
                        return new ConfirmationAttempt(plan.id(), null);
                    } catch (BusinessException exception) {
                        return new ConfirmationAttempt(null, exception.getCode());
                    } finally {
                        UserContext.clear();
                    }
                }));
            }
            assertThat(ready.await(5, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<ConfirmationAttempt> attempts = new ArrayList<>();
            for (Future<ConfirmationAttempt> future : futures) {
                attempts.add(future.get(15, TimeUnit.SECONDS));
            }
            return attempts;
        }
    }

    private long createProposal(long userId) {
        UserContext.setUserId(userId);
        PlanProposalVO proposal = proposals.create(request());
        UserContext.clear();
        return proposal.id();
    }

    private CreatePlanProposalRequest request() {
        return new CreatePlanProposalRequest(
                UUID.randomUUID(), LocalDate.now(), 7, 20, List.of());
    }

    private long seedUser(String prefix) {
        return jdbc.queryForObject("""
                INSERT INTO users (username, password_hash)
                VALUES (?, 'test-hash') RETURNING id
                """, Long.class, "ph_" + prefix.substring(0, Math.min(prefix.length(), 8))
                + "_" + UUID.randomUUID().toString().substring(0, 4));
    }

    private long seedBook(long userId, String title) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (
                    user_id, title, original_filename, object_key, file_hash, file_size, reading_status
                ) VALUES (?, ?, ?, ?, ?, 1024, 'READING') RETURNING id
                """, Long.class, userId, title, title + ".epub", "books/" + userId + "/" + key,
                key + key);
    }

    private void seedReadyOutline(long userId, long bookId) throws Exception {
        String content = "x".repeat(2500);
        SourceAnchor anchor = new SourceAnchor("Chapter", 1, 0, content);
        jdbc.update("""
                INSERT INTO parse_jobs (
                    user_id, book_id, status, total_chunks, embedding_model, pipeline_version
                ) VALUES (?, ?, 'READY', 1, ?, 'test-v1')
                """, userId, bookId, MODEL);
        jdbc.update("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, 0, 'Chapter', CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                """, userId, bookId, json.writeValueAsString(anchor), content, VECTOR, MODEL);
        jdbc.update("""
                INSERT INTO reading_progress (
                    user_id, book_id, cfi, progress_percent, spine_index, client_updated_at
                ) VALUES (?, ?, 'epubcfi(/6/2)', 10, 1, ?)
                """, userId, bookId, OffsetDateTime.now(ZoneOffset.UTC));
    }

    private String draftJson(long userId, long proposalId) {
        return jdbc.queryForObject("""
                SELECT draft_json::text FROM reading_plan_proposals
                WHERE user_id = ? AND id = ?
                """, String.class, userId, proposalId);
    }

    private void updateDraft(long userId, long proposalId, ObjectNode draft) throws Exception {
        jdbc.update("""
                UPDATE reading_plan_proposals SET draft_json = CAST(? AS jsonb)
                WHERE user_id = ? AND id = ?
                """, json.writeValueAsString(draft), userId, proposalId);
    }

    private long planCount(long userId) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM reading_plans WHERE user_id = ?", Long.class, userId);
    }

    private long activePlanCount(long userId) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM reading_plans WHERE user_id = ? AND status = 'ACTIVE'
                """, Long.class, userId);
    }

    private long proposalCount(long userId, String status) {
        return jdbc.queryForObject("""
                SELECT COUNT(*) FROM reading_plan_proposals WHERE user_id = ? AND status = ?
                """, Long.class, userId, status);
    }

    private void assertBusinessCode(int code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(code));
    }

    private record ConfirmationAttempt(Long planId, Integer errorCode) {
    }
}

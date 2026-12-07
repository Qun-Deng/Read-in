package com.readingagent.modules.plan.persistence;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.ReadingPlan;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import io.jsonwebtoken.Jwts;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "plan.replan.schedule.enabled=false")
@Testcontainers
class ReadingPlanStoreIntegrationTest {
    private static final LocalDate START = LocalDate.of(2026, 12, 7);
    private static final LocalDate END = START.plusDays(6);
    private static final String INPUT = "{\"days\":7,\"dailyMinutes\":30}";

    @Container
    @ServiceConnection
    static final PostgreSQLContainer<?> POSTGRES = new PostgreSQLContainer<>("pgvector/pgvector:pg17");

    @DynamicPropertySource
    static void jwtProperties(DynamicPropertyRegistry registry) {
        String secret = Base64.getEncoder().encodeToString(Jwts.SIG.HS256.key().build().getEncoded());
        registry.add("jwt.secret", () -> secret);
    }

    @Autowired ReadingPlanStore store;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    private long user;
    private long book;

    @BeforeEach
    void setUp() {
        user = seedUser();
        book = seedBook(user);
        UserContext.setUserId(user);
    }

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void pendingRequestsAreIdempotentAndRejectionIsTerminal() throws Exception {
        var request = pending(UUID.randomUUID(), "evaluation", null);
        var proposal = store.savePending(request);
        assertThat(proposal.status()).isEqualTo(PlanProposal.Status.PENDING);
        assertThat(proposal.confirmedAt()).isNull();
        assertThat(json.readTree(proposal.draftJson())).isEqualTo(json.readTree(request.draftJson()));
        assertThat(store.active()).isNull();

        var retry = new PlanProposal.Pending(request.requestId(), request.dedupKey(), request.kind(),
                null, null, "{\"dailyMinutes\":30,\"days\":7}", "{}", null, request.expiresAt().plusHours(1));
        assertThat(store.savePending(retry)).isEqualTo(proposal);
        var changed = new PlanProposal.Pending(request.requestId(), request.dedupKey(), request.kind(),
                null, null, "{\"days\":8}", "{}", null, request.expiresAt());
        assertThat(store.savePending(changed)).isEqualTo(proposal);
        var duplicate = pending(UUID.randomUUID(), "evaluation", null);
        assertThat(store.savePending(duplicate)).isEqualTo(proposal);

        assertThat(store.recordRejection(proposal.id())).isTrue();
        assertThat(store.recordRejection(proposal.id())).isFalse();
        assertThat(saveVersion(proposal)).isNull();
        assertThat(store.savePending(request).status()).isEqualTo(PlanProposal.Status.REJECTED);
        assertThat(store.savePending(duplicate).id()).isNotEqualTo(proposal.id());
        assertThat(store.active()).isNull();
    }

    @Test
    void expiredProposalsCannotBeActivatedAndReleasePendingKeys() {
        var proposal = store.savePending(pending(UUID.randomUUID(), "due", null));
        jdbc.update("""
                UPDATE reading_plan_proposals
                SET created_at = now() - interval '2 hours', expires_at = now() - interval '1 hour'
                WHERE user_id = ? AND id = ?
                """, user, proposal.id());

        assertThat(saveVersion(proposal)).isNull();
        assertThat(store.recordRejection(proposal.id())).isFalse();
        assertThat(store.findProposal(proposal.id()).status()).isEqualTo(PlanProposal.Status.EXPIRED);
        assertThat(store.active()).isNull();
        assertThat(store.savePending(pending(UUID.randomUUID(), "due", null)).id())
                .isNotEqualTo(proposal.id());
    }

    @Test
    void preservesPriorVersionsAndReturnsStoredItemsInReadingOrder() {
        long otherBook = seedBook(user);
        var initial = store.savePending(pending(UUID.randomUUID(), null, null));
        var first = store.saveConfirmedVersion(initial.id(), START, END, 30,
                List.of(slot(otherBook, 2), slot(book, 1)));
        assertThat(first.version()).isEqualTo(1);
        assertThat(first.sourceProposalId()).isEqualTo(initial.id());
        assertThat(store.active()).isEqualTo(first);
        var confirmed = store.findProposal(initial.id());
        assertThat(confirmed.status()).isEqualTo(PlanProposal.Status.CONFIRMED);
        assertThat(confirmed.confirmedAt()).isNotNull();
        assertThat(store.recordRejection(initial.id())).isFalse();
        var items = store.items(first.id());
        assertThat(items).extracting(ReadingPlanItem::bookId).containsExactly(book, otherBook);
        assertThat(items).allMatch(item -> item.status() == ReadingPlanItem.Status.PLANNED);
        assertThat(items.getFirst().startSpineIndex()).isEqualTo(1);
        assertThat(items.getFirst().startChunkIndex()).isZero();

        var replacement = store.savePending(pending(UUID.randomUUID(), null, first));
        var second = saveVersion(replacement);
        assertThat(second.version()).isEqualTo(2);
        assertThat(store.active()).isEqualTo(second);
        assertThat(store.findPlan(first.id()).status()).isEqualTo(ReadingPlan.Status.SUPERSEDED);
        assertThat(store.items(first.id())).isEqualTo(items);
        assertThat(saveVersion(replacement)).isEqualTo(second);
        assertThat(store.items(second.id())).hasSize(1);

        jdbc.update("DELETE FROM books WHERE user_id = ? AND id = ?", user, book);
        assertThat(store.items(first.id()).getFirst().bookId()).isNull();
        assertThat(store.items(second.id()).getFirst().plannedMinutes()).isEqualTo(15);
        assertThat(store.active()).isEqualTo(second);
    }

    @Test
    void databaseEnforcesConfirmedSourcesAndOneActiveVersionPerUser() {
        var proposal = store.savePending(pending(UUID.randomUUID(), null, null));
        assertThatThrownBy(() -> jdbc.update("""
                INSERT INTO reading_plans (user_id, version, start_date, end_date, daily_minutes, source_proposal_id)
                VALUES (?, 1, ?, ?, 30, ?)
                """, user, START, END, proposal.id()))
                .isInstanceOf(DataIntegrityViolationException.class)
                .hasMessageContaining("fk_reading_plans_source");

        var first = saveVersion(proposal);
        var second = saveVersion(store.savePending(pending(UUID.randomUUID(), null, first)));
        assertThatThrownBy(() -> jdbc.update("""
                UPDATE reading_plans SET status = 'ACTIVE' WHERE user_id = ? AND id = ?
                """, user, first.id()))
                .isInstanceOf(DuplicateKeyException.class)
                .hasMessageContaining("uk_reading_plans_active");
        assertThat(store.active()).isEqualTo(second);
    }

    @Test
    void isolatesRequestsPlansAndItemsAndRollsBackForeignBookWrites() {
        var request = pending(UUID.randomUUID(), "same-key", null);
        var ownerProposal = store.savePending(request);
        long other = seedUser();
        long otherBook = seedBook(other);
        UserContext.setUserId(other);
        assertThat(store.findProposal(ownerProposal.id())).isNull();
        assertThat(store.recordRejection(ownerProposal.id())).isFalse();
        assertThat(saveVersion(ownerProposal)).isNull();
        var otherProposal = store.savePending(request);
        assertThat(otherProposal.id()).isNotEqualTo(ownerProposal.id());

        UserContext.setUserId(user);
        var first = saveVersion(ownerProposal);
        var replacement = store.savePending(pending(UUID.randomUUID(), null, first));
        assertCode(409, () -> store.saveConfirmedVersion(replacement.id(), START, END, 30,
                List.of(slot(book, 1), slot(otherBook, 2))));
        assertThat(store.active()).isEqualTo(first);
        assertThat(store.findProposal(replacement.id()).status()).isEqualTo(PlanProposal.Status.PENDING);

        UserContext.setUserId(other);
        assertThat(store.active()).isNull();
        assertThat(store.findPlan(first.id())).isNull();
        assertThat(store.items(first.id())).isEmpty();
        assertCode(409, () -> store.savePending(pending(UUID.randomUUID(), null, first)));
        UserContext.clear();
        assertCode(401, store::active);
        assertCode(401, () -> store.savePending(request));
    }

    @Test
    void invalidCoordinatesDatesAndMinutesNeverLeavePartialPlans() {
        var proposal = store.savePending(pending(UUID.randomUUID(), null, null));
        var backwards = new ReadingPlanItem.Slot(book, START, 2, 5, 3, 4, 10, 1);
        assertThatThrownBy(() -> store.saveConfirmedVersion(proposal.id(), START, END, 30, List.of(backwards)))
                .isInstanceOf(DataIntegrityViolationException.class);
        assertThatThrownBy(() -> store.saveConfirmedVersion(proposal.id(), START, END.minusDays(1), 30,
                List.of(slot(book, 1)))).isInstanceOf(DataIntegrityViolationException.class);
        assertCode(409, () -> store.saveConfirmedVersion(proposal.id(), START, END, 20,
                List.of(slot(book, 1), slot(seedBook(user), 2))));
        assertCode(409, () -> store.saveConfirmedVersion(proposal.id(), START.plusDays(1),
                END.plusDays(1), 30, List.of(slot(book, 1))));
        assertThat(store.active()).isNull();
        assertThat(store.findProposal(proposal.id()).status()).isEqualTo(PlanProposal.Status.PENDING);
        assertThat(saveVersion(proposal).version()).isEqualTo(1);
    }

    private PlanProposal.Pending pending(UUID requestId, String key, ReadingPlan base) {
        return new PlanProposal.Pending(requestId, key,
                base == null ? PlanProposal.Kind.INITIAL : PlanProposal.Kind.REPLAN,
                base == null ? null : base.id(), base == null ? null : base.version(),
                INPUT, "{\"days\":7}", "Test schedule", OffsetDateTime.now(ZoneOffset.UTC).plusHours(1));
    }

    private ReadingPlanItem.Slot slot(long bookId, int position) {
        return new ReadingPlanItem.Slot(bookId, START, 1, 0, 2, 5, 15, position);
    }

    private ReadingPlan saveVersion(PlanProposal proposal) {
        return store.saveConfirmedVersion(proposal.id(), START, END, 30, List.of(slot(book, 1)));
    }

    private long seedUser() {
        return jdbc.queryForObject(
                "INSERT INTO users (username, password_hash) VALUES (?, 'test-hash') RETURNING id",
                Long.class, "plan_" + UUID.randomUUID());
    }

    private long seedBook(long owner) {
        String key = UUID.randomUUID().toString().replace("-", "");
        return jdbc.queryForObject("""
                INSERT INTO books (user_id, title, original_filename, object_key, file_hash, file_size)
                VALUES (?, 'Plan book', 'book.epub', ?, ?, 1024) RETURNING id
                """, Long.class, owner, "books/" + owner + "/" + key, key + key);
    }

    private void assertCode(int code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(code));
    }
}

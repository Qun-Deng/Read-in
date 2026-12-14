package com.readingagent.modules.plan.tool;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.agent.budget.AgentBudgetSpec;
import com.readingagent.modules.agent.budget.AgentRunBudget;
import com.readingagent.modules.agent.budget.AgentBudgetExceededException;
import com.readingagent.modules.plan.model.PlanProposal;
import com.readingagent.modules.plan.model.ReadingPlanItem;
import com.readingagent.modules.plan.persistence.ReadingPlanStore;
import com.readingagent.modules.pipeline.parser.SourceAnchor;
import io.jsonwebtoken.Jwts;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.transaction.annotation.Transactional;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(properties = "plan.replan.schedule.enabled=false")
@Testcontainers
@Transactional
class PlanReadToolsIntegrationTest {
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

    @Autowired PlanProfileTool profileTool;
    @Autowired PlanReadingBehaviorTool behaviorTool;
    @Autowired PlanBookOutlineTool outlineTool;
    @Autowired PlanAdherenceTool adherenceTool;
    @Autowired ReadingPlanStore plans;
    @Autowired JdbcTemplate jdbc;
    @Autowired ObjectMapper json;

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void readToolsAreBoundedAndScopedToTheAuthenticatedUser() throws Exception {
        long userA = seedUser("a");
        long userB = seedUser("b");
        long bookA = seedBook(userA, "Owned book");
        long bookB = seedBook(userB, "Foreign book");
        seedProfile(userA, 5, "social science", "A private profile statement ".repeat(30));
        seedProfile(userB, 2, "foreign subject", "Foreign profile");
        LocalDate asOf = LocalDate.of(2026, 12, 7);
        seedSession(userA, bookA, asOf.minusDays(2), 9, 60);
        seedSession(userA, bookA, asOf.minusDays(1), 9, 30);
        seedSession(userA, bookA, asOf.minusDays(40), 9, 120);
        seedSession(userB, bookB, asOf.minusDays(1), 9, 120);
        seedReadyBookOutline(userA, bookA);
        UserContext.setUserId(userA);

        PlanProfileTool.Snapshot profile = profileTool.execute(new PlanProfileTool.Query(4));
        assertThat(profile.profileVersion()).isEqualTo(5);
        assertThat(profile.facets()).extracting(PlanProfileTool.Facet::value)
                .contains("social science", "inferred topic");
        assertThat(profile.facets()).anyMatch(
                facet -> facet.value().equals("inferred topic") && facet.statementTruncated());
        assertThat(profile.omittedFacetCount()).isEqualTo(1);
        assertThat(profile.truncated()).isTrue();
        assertThat(profile.toString()).doesNotContain("foreign subject");

        PlanReadingBehaviorTool.Snapshot behavior =
                behaviorTool.execute(new PlanReadingBehaviorTool.Query(asOf, 28));
        assertThat(behavior.totalSessions()).isEqualTo(2);
        assertThat(behavior.activeDays()).isEqualTo(2);
        assertThat(behavior.totalSeconds()).isEqualTo(5400);
        assertThat(behavior.averageSessionSeconds()).isEqualTo(2700);
        assertThat(behavior.averageActiveDaySeconds()).isEqualTo(2700);
        assertThat(behavior.preferredHour()).isEqualTo(9);
        assertThat(behavior.preferredWindow()).isEqualTo(PlanReadingBehaviorTool.Window.MORNING);

        PlanBookOutlineTool.Snapshot outline =
                outlineTool.execute(new PlanBookOutlineTool.Query(1, 1));
        assertThat(outline.books()).hasSize(1);
        PlanBookOutlineTool.BookOutline book = outline.books().getFirst();
        assertThat(book.bookId()).isEqualTo(bookA);
        assertThat(book.chapters()).containsExactly(
                new PlanBookOutlineTool.Chapter(1, "Chapter one", 0, 1, 10));
        assertThat(book.omittedChapterCount()).isEqualTo(1);
        assertThat(outline.chaptersTruncated()).isTrue();
        assertThat(outline.toString()).doesNotContain("Foreign book");

        AgentRunBudget budget = new AgentRunBudget(new AgentBudgetSpec(4, 4, 10_000));
        budget.call(profileTool, new PlanProfileTool.Query(1));
        budget.call(behaviorTool, new PlanReadingBehaviorTool.Query(asOf, 28));
        budget.call(outlineTool, new PlanBookOutlineTool.Query(1, 1));
        budget.call(adherenceTool, new PlanAdherenceTool.Query(asOf));
        assertThatThrownBy(budget::step)
                .isInstanceOf(AgentBudgetExceededException.class)
                .hasMessage("Step budget exceeded");

        UserContext.setUserId(userB);
        assertThat(profileTool.execute(new PlanProfileTool.Query(4)).facets())
                .extracting(PlanProfileTool.Facet::value)
                .contains("foreign subject");
        assertThat(behaviorTool.execute(new PlanReadingBehaviorTool.Query(asOf, 28)).totalSeconds())
                .isEqualTo(7_200);
        assertThat(outlineTool.execute(new PlanBookOutlineTool.Query(1, 1)).books().getFirst().bookId())
                .isEqualTo(bookB);

        UserContext.clear();
        assertCode(401, () -> profileTool.execute(new PlanProfileTool.Query(1)));
        assertCode(401, () -> behaviorTool.execute(new PlanReadingBehaviorTool.Query(asOf, 7)));
        assertCode(401, () -> outlineTool.execute(new PlanBookOutlineTool.Query(1, 1)));
        assertCode(401, () -> adherenceTool.execute(new PlanAdherenceTool.Query(asOf)));
    }

    @Test
    void adherenceComparesCompletedPlanDaysWithActualSessions() {
        long user = seedUser("adherence");
        long otherUser = seedUser("other");
        long firstBook = seedBook(user, "First");
        long secondBook = seedBook(user, "Second");
        long foreignBook = seedBook(otherUser, "Foreign");
        LocalDate start = LocalDate.of(2026, 12, 1);
        LocalDate end = start.plusDays(6);
        LocalDate evaluation = start.plusDays(2);
        UserContext.setUserId(user);
        createPlan(start, end, List.of(
                slot(firstBook, start, 1, 20),
                slot(secondBook, start, 2, 10),
                slot(firstBook, start.plusDays(1), 1, 30)));
        seedSessionAt(user, firstBook, start, 20, 15);
        seedSessionAt(user, secondBook, start, 21, 15);
        seedSessionAt(user, firstBook, end, 20, 45);
        seedSessionAt(otherUser, foreignBook, start, 20, 120);

        PlanAdherenceTool.Snapshot result =
                adherenceTool.execute(new PlanAdherenceTool.Query(evaluation));
        assertThat(result.hasPlan()).isTrue();
        assertThat(result.planVersion()).isEqualTo(1);
        assertThat(result.metricsEndDate()).isEqualTo(start.plusDays(1));
        assertThat(result.plannedDays()).isEqualTo(2);
        assertThat(result.activeActualDays()).isEqualTo(1);
        assertThat(result.missedPlanDays()).isEqualTo(1);
        assertThat(result.plannedMinutes()).isEqualTo(60);
        assertThat(result.actualMinutes()).isEqualTo(30);
        assertThat(result.averageActualMinutesPerPlannedDay()).isEqualTo(15);
        assertThat(result.adherenceRatio()).isEqualTo(0.5);
        assertThat(result.days()).extracting(PlanAdherenceTool.DayAdherence::date)
                .containsExactly(start, start.plusDays(1));
        assertThat(result.days().get(0).adherenceRatio()).isEqualTo(1);
        assertThat(result.days().get(1).missed()).isTrue();
        assertThat(result.books()).extracting(PlanAdherenceTool.BookAdherence::bookTitle)
                .containsExactly("First", "Second");
        assertThat(result.books()).extracting(PlanAdherenceTool.BookAdherence::actualMinutes)
                .containsExactly(15.0, 15.0);

        UserContext.setUserId(otherUser);
        assertThat(adherenceTool.execute(new PlanAdherenceTool.Query(evaluation)).hasPlan()).isFalse();
    }

    @Test
    void rejectsUnboundedToolInputs() {
        assertThatThrownBy(() -> new PlanProfileTool.Query(0))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlanReadingBehaviorTool.Query(LocalDate.now(), 29))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlanBookOutlineTool.Query(2, 101))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new PlanAdherenceTool.Query(null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void planSelectionIsAppliedBeforeTheOutlineLimit() {
        long user = seedUser("selection");
        long chosen = seedBook(user, "Selected");
        for (int i = 0; i < 11; i++) seedBook(user, "Later " + i);
        jdbc.update("UPDATE books SET reading_status = 'UNREAD' WHERE user_id = ?", user);
        long reading = seedBook(user, "Reading");
        UserContext.setUserId(user);
        var result = outlineTool.execute(new PlanBookOutlineTool.Query(2, 10, List.of(chosen)));
        assertThat(result.books()).extracting(PlanBookOutlineTool.BookOutline::bookId)
                .containsExactly(reading, chosen);
        assertThat(result.booksTruncated()).isFalse();
        assertThat(outlineTool.execute(new PlanBookOutlineTool.Query(1, 10, List.of(chosen)))
                .booksTruncated()).isTrue();
    }

    @Test
    void emptyUsersReceiveEmptySnapshotsWithoutFallbackData() {
        long user = seedUser("empty");
        LocalDate asOf = LocalDate.of(2026, 12, 7);
        UserContext.setUserId(user);

        PlanProfileTool.Snapshot profile = profileTool.execute(new PlanProfileTool.Query(20));
        assertThat(profile.profileVersion()).isZero();
        assertThat(profile.facets()).isEmpty();
        assertThat(profile.truncated()).isFalse();

        PlanReadingBehaviorTool.Snapshot behavior =
                behaviorTool.execute(new PlanReadingBehaviorTool.Query(asOf, 28));
        assertThat(behavior.totalSessions()).isZero();
        assertThat(behavior.activeDays()).isZero();
        assertThat(behavior.preferredHour()).isNull();
        assertThat(behavior.preferredWindow()).isEqualTo(PlanReadingBehaviorTool.Window.UNKNOWN);

        PlanBookOutlineTool.Snapshot outline =
                outlineTool.execute(new PlanBookOutlineTool.Query(5, 20));
        assertThat(outline.books()).isEmpty();

        PlanAdherenceTool.Snapshot adherence =
                adherenceTool.execute(new PlanAdherenceTool.Query(asOf));
        assertThat(adherence.hasPlan()).isFalse();
        assertThat(adherence.days()).isEmpty();
        assertThat(adherence.books()).isEmpty();
    }

    private void createPlan(
            LocalDate start, LocalDate end, List<ReadingPlanItem.Slot> slots) {
        PlanProposal proposal = plans.savePending(new PlanProposal.Pending(
                UUID.randomUUID(), null, PlanProposal.Kind.INITIAL, null, null,
                "{\"window\":\"test\"}", "{\"items\":[]}", "Test plan", now().plusHours(1)));
        plans.saveConfirmedVersion(proposal.id(), start, end, 60, slots);
    }

    private ReadingPlanItem.Slot slot(
            long bookId, LocalDate date, int position, int minutes) {
        return new ReadingPlanItem.Slot(bookId, date, 1, 0, 1, 5, minutes, position);
    }

    private long seedUser(String suffix) {
        return jdbc.queryForObject("""
                INSERT INTO users (username, password_hash)
                VALUES (?, 'test-hash') RETURNING id
                """, Long.class, "pt_" + suffix + "_" + UUID.randomUUID().toString().substring(0, 8));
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

    private void seedProfile(long userId, long version, String topic, String inferredStatement) {
        jdbc.update("""
                INSERT INTO reader_profiles (user_id, version) VALUES (?, ?)
                """, userId, version);
        jdbc.update("""
                INSERT INTO profile_facets (
                    user_id, facet_type, facet_value, normalized_value, stance, origin
                ) VALUES (?, 'TOPIC', ?, ?, 'LIKE', 'EXPLICIT')
                """, userId, topic, topic);
        jdbc.update("""
                INSERT INTO profile_facets (
                    user_id, facet_type, facet_value, normalized_value, stance, origin,
                    confidence, statement
                ) VALUES (?, 'TOPIC', 'inferred topic', 'inferred topic', 'LIKE', 'INFERRED', 0.8, ?)
                """, userId, inferredStatement);
        jdbc.update("""
                INSERT INTO profile_facets (
                    user_id, facet_type, facet_value, normalized_value, stance, origin
                ) VALUES (?, 'GOAL', 'Finish a chapter', 'finish a chapter', 'NEUTRAL', 'EXPLICIT')
                """, userId);
        jdbc.update("""
                INSERT INTO profile_facets (
                    user_id, facet_type, facet_value, normalized_value, stance, origin
                ) VALUES (?, 'READING_WINDOW', 'Evening', 'evening', 'NEUTRAL', 'EXPLICIT')
                """, userId);
        jdbc.update("""
                INSERT INTO profile_facets (
                    user_id, facet_type, facet_value, normalized_value, stance, origin,
                    confidence, statement
                ) VALUES (
                    ?, 'TOPIC', 'secondary inferred', 'secondary inferred',
                    'NEUTRAL', 'INFERRED', 0.4, 'Secondary inferred statement'
                )
                """, userId);
    }

    private void seedReadyBookOutline(long userId, long bookId) throws Exception {
        jdbc.update("""
                INSERT INTO parse_jobs (
                    user_id, book_id, status, total_chunks, embedding_model, pipeline_version
                ) VALUES (?, ?, 'READY', 4, ?, 'test-v1')
                """, userId, bookId, MODEL);
        seedChunk(userId, bookId, 0, 1, "Chapter one", "aaaaaa");
        seedChunk(userId, bookId, 1, 1, "Chapter one", "bbbb");
        seedChunk(userId, bookId, 2, 2, "Chapter two", "cccc");
        seedChunk(userId, bookId, 3, 2, "Chapter two", "dddd");
        jdbc.update("""
                INSERT INTO reading_progress (
                    user_id, book_id, cfi, progress_percent, spine_index, client_updated_at
                ) VALUES (?, ?, 'epubcfi(/6/4)', 20, 1, ?)
                """, userId, bookId, now());
    }

    private void seedChunk(
            long userId, long bookId, int chunkIndex, int spineIndex, String chapter, String content)
            throws Exception {
        String anchor = json.writeValueAsString(
                new SourceAnchor(chapter, spineIndex, chunkIndex, content));
        jdbc.update("""
                INSERT INTO book_chunks (
                    user_id, book_id, chunk_index, chapter_title, anchor_json,
                    content, embedding, embedding_model
                ) VALUES (?, ?, ?, ?, CAST(? AS jsonb), ?, CAST(? AS vector), ?)
                """, userId, bookId, chunkIndex, chapter, anchor, content, VECTOR, MODEL);
    }

    private void seedSession(long userId, long bookId, LocalDate date, int hour, int minutes) {
        seedSessionAt(userId, bookId, date, hour, minutes);
    }

    private void seedSessionAt(
            long userId, long bookId, LocalDate date, int hour, int minutes) {
        LocalDateTime local = date.atTime(hour, 0);
        OffsetDateTime started = local.atOffset(ZoneOffset.UTC);
        jdbc.update("""
                INSERT INTO reading_sessions (
                    user_id, book_id, client_session_id, started_at, read_date,
                    local_started_at, duration_seconds
                ) VALUES (?, ?, ?, ?, ?, ?, ?)
                """, userId, bookId, UUID.randomUUID(), started, date, local, minutes * 60);
    }

    private OffsetDateTime now() {
        return OffsetDateTime.now(ZoneOffset.UTC);
    }

    private void assertCode(int code, Runnable action) {
        assertThatThrownBy(action::run).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.getCode()).isEqualTo(code));
    }
}

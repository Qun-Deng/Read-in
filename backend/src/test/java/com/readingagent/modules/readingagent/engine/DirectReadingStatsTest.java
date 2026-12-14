package com.readingagent.modules.readingagent.engine;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.modules.reading.model.vo.ReadingTotalsVO;
import com.readingagent.modules.readingagent.task.DirectStatsRequest.Metric;
import com.readingagent.modules.reading.service.ReadingService;
import com.readingagent.modules.readingagent.context.GranularContextAssembler;
import com.readingagent.modules.readingagent.model.ReadingAgentRequest;
import com.readingagent.modules.readingagent.model.ResolvedScope;
import com.readingagent.modules.readingagent.model.ScopeLevel;
import com.readingagent.modules.readingagent.task.DirectStatsRequest;
import com.readingagent.modules.readingagent.task.DirectStatsRequest.Period;
import com.readingagent.modules.readingagent.task.TaskRouter;
import com.readingagent.modules.readingagent.task.TaskRouter.Task;
import com.readingagent.modules.readingagent.tool.ScopeAwareToolBinder;
import com.readingagent.modules.retrieval.service.ReadingPositionResolver;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.jdbc.core.JdbcTemplate;

class DirectReadingStatsTest {
    private static final ZoneId SHANGHAI = ZoneId.of("Asia/Shanghai");
    private static final Clock FIXED_CLOCK = Clock.fixed(Instant.parse("2026-12-12T16:01:00Z"), ZoneOffset.UTC);

    private ResolvedScope libraryScope() {
        return new ResolvedScope(7L, ScopeLevel.LIBRARY, null, null, null, false, null,
                null, null, SHANGHAI, UUID.randomUUID());
    }

    private ResolvedScope bookScope() {
        return new ResolvedScope(7L, ScopeLevel.READ_SO_FAR, 10L, "测试书", 1, true, 5,
                null, null, SHANGHAI, UUID.randomUUID());
    }

    private ReadingAgentRequest req(String question) {
        return new ReadingAgentRequest(null, UUID.randomUUID(), question, null, null);
    }

    @Test
    void parsesPureStatsQuestionsAndRejectsAdvisoryPlanAndBookQueries() {
        assertThat(DirectStatsRequest.parse("我今天读了几分钟？")).contains(new DirectStatsRequest(Period.TODAY, Metric.DURATION));
        assertThat(DirectStatsRequest.parse("今日阅读时长是多少")).contains(new DirectStatsRequest(Period.TODAY, Metric.DURATION));
        assertThat(DirectStatsRequest.parse("我这周读了多久")).contains(new DirectStatsRequest(Period.WEEK, Metric.DURATION));
        assertThat(DirectStatsRequest.parse("本月阅读时长")).contains(new DirectStatsRequest(Period.MONTH, Metric.DURATION));
        assertThat(DirectStatsRequest.parse("我一共读了多少小时")).contains(new DirectStatsRequest(Period.TOTAL, Metric.DURATION));
        assertThat(DirectStatsRequest.parse("昨天读了多少本书？")).contains(new DirectStatsRequest(Period.YESTERDAY, Metric.BOOKS));
        assertThat(DirectStatsRequest.parse("近30天读了几次")).contains(new DirectStatsRequest(Period.LAST_30, Metric.SESSIONS));
        assertThat(DirectStatsRequest.parse("最近七天读了几天")).contains(new DirectStatsRequest(Period.LAST_7, Metric.ACTIVE_DAYS));
        for (String q : List.of("今天读了多少页？", "今天和昨天读了多久？", "本周读了几次，多久？", "今天读了多少字")) {
            assertThat(DirectStatsRequest.parse(q)).isEmpty();
        }

        // Must never misclassify advice, plans, book names, or reviews as pure stats.
        assertThat(DirectStatsRequest.parse("今天读多久合适？")).isEmpty();
        assertThat(DirectStatsRequest.parse("每天应该读几分钟比较合适")).isEmpty();
        assertThat(DirectStatsRequest.parse("帮我回顾一下这周读了什么")).isEmpty();
        assertThat(DirectStatsRequest.parse("这周读了哪几本书")).isEmpty();
        assertThat(DirectStatsRequest.parse("把今天的阅读计划调整为20分钟")).isEmpty();
        assertThat(DirectStatsRequest.parse("比较《局外人》和《鼠疫》的阅读时长")).isEmpty();
    }

    @Test
    void routesOnlyInLibraryScopeWhenFlagEnabled() {
        TaskRouter enabled = new TaskRouter(false, false, false, true);
        TaskRouter disabled = new TaskRouter(false, false, false, false);

        assertThat(enabled.route(libraryScope(), req("我今天读了几分钟？"), false).task()).isEqualTo(Task.DIRECT_STATS);
        assertThat(disabled.route(libraryScope(), req("我今天读了几分钟？"), false).task()).isEqualTo(Task.LEGACY);
        assertThat(enabled.route(bookScope(), req("我今天读了几分钟？"), false).task()).isEqualTo(Task.LEGACY);
        assertThat(enabled.route(libraryScope(), req("今天读多久合适？"), false).task()).isEqualTo(Task.LEGACY);
    }

    @Test
    void executesDirectStatsWithZeroLlmCallsInReaderTimeZone() {
        ReadingService readingService = mock(ReadingService.class);
        when(readingService.getTotals(any(), any())).thenReturn(new ReadingTotalsVO(1500, 6, 2, 3));

        DirectReadingStats directStats = new DirectReadingStats(readingService, FIXED_CLOCK);
        ReadingAgentEngine engine = new ReadingAgentEngine(
                Optional.empty(), // Even with no LLM configured, DIRECT_STATS must succeed!
                mock(ScopeAwareToolBinder.class),
                new GranularContextAssembler(new ObjectMapper()),
                mock(ReadingPositionResolver.class),
                mock(JdbcTemplate.class),
                Optional.empty(),
                new TaskRouter(false, false, false, true),
                null,
                null,
                Optional.of(directStats),
                null,
                3,
                6);

        var todayRes = engine.execute(libraryScope(), 1L, req("我今天读了几分钟？"), List.of(), null);
        assertThat(todayRes.task()).isEqualTo(Task.DIRECT_STATS);
        assertThat(todayRes.decisionRounds()).isZero();
        assertThat(todayRes.toolCalls()).isOne();
        String todayText = String.join("", todayRes.tokenStream().collectList().block());
        assertThat(todayText).contains("Asia/Shanghai", "25 分钟");
        LocalDate today = LocalDate.of(2026, 12, 13);
        verify(readingService).getTotals(today, today);
        for (var pair : List.of(List.of("我这周读了几次", "6 次"), List.of("本月阅读了几天", "2 天"),
                List.of("昨天读了多少本书", "3 本"), List.of("最近7天读了多久", "25 分钟"),
                List.of("近30天阅读时长", "25 分钟"))) {
            var result = engine.execute(libraryScope(), 1L, req(pair.getFirst()), List.of(), null);
            assertThat(result.tokenStream().blockFirst()).contains(pair.getLast());
        }
        verify(readingService, org.mockito.Mockito.times(2)).getTotals(today.minusDays(6), today);
        verify(readingService).getTotals(today.minusDays(29), today);
        verify(readingService).getTotals(today.withDayOfMonth(1), today);
        verify(readingService).getTotals(today.minusDays(1), today.minusDays(1));
        assertThat(Period.WEEK.start(today.plusDays(1))).isEqualTo(today.plusDays(1));
    }
}

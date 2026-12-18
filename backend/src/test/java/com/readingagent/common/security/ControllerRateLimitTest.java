package com.readingagent.common.security;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.exception.GlobalExceptionHandler;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.modules.auth.controller.AuthController;
import com.readingagent.modules.auth.model.dto.LoginRequest;
import com.readingagent.modules.auth.service.AuthService;
import com.readingagent.modules.book.controller.BookController;
import com.readingagent.modules.book.service.BookService;
import com.readingagent.modules.graph.community.GraphCommunityService;
import com.readingagent.modules.graph.controller.GraphController;
import com.readingagent.modules.note.controller.NoteController;
import com.readingagent.modules.note.controller.NoteManagementController;
import com.readingagent.modules.note.service.NoteService;
import com.readingagent.modules.plan.controller.PlanController;
import com.readingagent.modules.plan.replan.PlanReplanService;
import com.readingagent.modules.plan.service.PlanProposalService;
import com.readingagent.modules.profile.controller.ReaderProfileController;
import com.readingagent.modules.profile.service.impl.ReaderProfileInferenceService;
import java.time.Clock;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

class ControllerRateLimitTest {
    @Test
    void failedLoginCountsBeforePasswordCheckAndDoesNotTrustForwardedHeaders() throws Exception {
        var auth = mock(AuthService.class);
        var request = new LoginRequest("reader", "invalid");
        when(auth.login(request)).thenThrow(new BusinessException("Invalid credentials"));
        var controller = new AuthController(auth, mock(JwtUtil.class), new AuthRateLimiter(1, 10));
        var mvc = MockMvcBuilders.standaloneSetup(controller)
                .setControllerAdvice(new GlobalExceptionHandler()).build();
        for (int attempt = 1; attempt <= 2; attempt++) {
            mvc.perform(post("/api/auth/login").contentType(MediaType.APPLICATION_JSON)
                            .header("X-Forwarded-For", "192.0.2." + attempt)
                            .content("""
                                    {"username":"reader","password":"invalid"}
                                    """))
                    .andExpect(status().is(attempt == 1 ? 400 : 429));
        }
        verify(auth).login(request);
    }

    @Test
    void accountLimitSurvivesAddressRotationAndExpiresWithTheWindow() {
        Clock clock = mock(Clock.class);
        var limiter = new AuthRateLimiter(1, 1, clock);
        limiter.checkLogin("a", "Reader");
        rejected(() -> limiter.checkLogin("b", "reader"));
        limiter.checkRegistration("a");
        rejected(() -> limiter.checkRegistration("a"));
        limiter.checkRenewal(5L);
        rejected(() -> limiter.checkRenewal(5L));
        when(clock.millis()).thenReturn(60_000L);
        limiter.checkLogin("a", "reader");
        limiter.checkRegistration("a");
        limiter.checkRenewal(5L);
    }

    @Test
    void rejectedWritesDoNotReachServicesOrAcquireStreamPermits() {
        var limiter = new AiRateLimiter(true, 1, 1);
        var plans = mock(PlanProposalService.class);
        var replans = mock(PlanReplanService.class);
        var profiles = mock(ReaderProfileInferenceService.class);
        var graph = mock(GraphCommunityService.class);
        var books = mock(BookService.class);
        var notes = mock(NoteService.class);
        var plan = new PlanController(plans, replans, 10, limiter);
        var profile = new ReaderProfileController(null, profiles, null, limiter);
        var management = new NoteManagementController(notes, limiter);
        limiter.checkRequest(9L);
        UserContext.runAs(9L, () -> {
            List<Runnable> writes = List.of(
                    () -> plan.createProposal(null), () -> plan.createReplan(null), () -> plan.confirm(1L),
                    () -> profile.refresh(null), () -> new GraphController(null, graph, limiter).rebuildCommunities(),
                    () -> new BookController(books, limiter).upload(null),
                    () -> new NoteController(notes, limiter).create(1L, null),
                    () -> management.update(1L, null), () -> management.delete(1L));
            writes.forEach(ControllerRateLimitTest::rejected);
        });
        verifyNoInteractions(plans, replans, profiles, graph, books, notes);
        assertThat(limiter.activeStreams(9L)).isZero();
        UserContext.runAs(10L, () -> management.delete(1L));
        verify(notes).deleteNote(1L);
    }

    private static void rejected(Runnable request) {
        assertThatThrownBy(request::run).isInstanceOfSatisfying(BusinessException.class,
                error -> assertThat(error.getCode()).isEqualTo(429));
    }
}

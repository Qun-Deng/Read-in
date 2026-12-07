package com.readingagent.modules.echo;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.echo.judge.EchoRelationJudge;
import com.readingagent.modules.echo.mapper.CrossBookEchoMapper;
import com.readingagent.modules.echo.model.EchoStatus;
import com.readingagent.modules.echo.model.entity.CrossBookEcho;
import com.readingagent.modules.echo.service.EchoSuggestionWriter;
import com.readingagent.modules.echo.service.impl.CrossBookEchoServiceImpl;
import com.readingagent.modules.note.mapper.NoteMapper;
import com.readingagent.modules.pipeline.chunk.mapper.BookChunkMapper;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class CrossBookEchoServiceTest {
    private final CrossBookEchoSkill echoSkill = mock(CrossBookEchoSkill.class);
    private final EchoRelationJudge relationJudge = mock(EchoRelationJudge.class);
    private final EchoSuggestionWriter suggestionWriter = mock(EchoSuggestionWriter.class);
    private final CrossBookEchoMapper echoMapper = mock(CrossBookEchoMapper.class);
    private final NoteMapper noteMapper = mock(NoteMapper.class);
    private final BookChunkMapper chunkMapper = mock(BookChunkMapper.class);
    private final CrossBookEchoServiceImpl service = new CrossBookEchoServiceImpl(
            echoSkill, relationJudge, suggestionWriter, echoMapper,
            noteMapper, chunkMapper, new ObjectMapper(),
            mock(com.readingagent.modules.graph.link.KnowledgeLinkWriter.class));

    @AfterEach
    void clearUser() {
        UserContext.clear();
    }

    @Test
    void rejectsSaveWhenAnotherReviewActionWinsTheConditionalUpdate() {
        UserContext.setUserId(7L);
        CrossBookEcho pending = echo(11L, EchoStatus.PENDING);
        CrossBookEcho ignored = echo(11L, EchoStatus.IGNORED);
        when(echoMapper.selectOne(any())).thenReturn(pending, ignored);
        when(echoMapper.markSavedIfPending(anyLong(), anyLong(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.save(11L))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(409));
    }

    @Test
    void rejectsIgnoreWhenSaveWinsTheConditionalUpdate() {
        UserContext.setUserId(7L);
        CrossBookEcho pending = echo(12L, EchoStatus.PENDING);
        CrossBookEcho saved = echo(12L, EchoStatus.SAVED);
        when(echoMapper.selectOne(any())).thenReturn(pending, saved);
        when(echoMapper.markIgnoredIfPending(anyLong(), anyLong(), any(), any())).thenReturn(0);

        assertThatThrownBy(() -> service.ignore(12L))
                .isInstanceOfSatisfying(BusinessException.class,
                        exception -> assertThat(exception.getCode()).isEqualTo(409));
    }

    private CrossBookEcho echo(Long id, EchoStatus status) {
        CrossBookEcho echo = new CrossBookEcho();
        echo.setId(id);
        echo.setUserId(7L);
        echo.setStatus(status.name());
        return echo;
    }
}

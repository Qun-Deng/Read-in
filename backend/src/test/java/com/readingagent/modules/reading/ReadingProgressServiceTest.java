package com.readingagent.modules.reading;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.book.mapper.BookMapper;
import com.readingagent.modules.reading.mapper.ReadingProgressMapper;
import com.readingagent.modules.reading.mapper.ReadingSessionMapper;
import com.readingagent.modules.reading.model.dto.UpdateProgressRequest;
import com.readingagent.modules.reading.model.entity.ReadingProgress;
import com.readingagent.modules.reading.service.impl.ReadingServiceImpl;
import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

class ReadingProgressServiceTest {
    private final BookMapper books = mock(BookMapper.class);
    private final ReadingProgressMapper progress = mock(ReadingProgressMapper.class);
    private final ReadingServiceImpl service = new ReadingServiceImpl(
            progress, mock(ReadingSessionMapper.class), books);

    @AfterEach
    void clearUserContext() {
        UserContext.clear();
    }

    @Test
    void forwardsSpineWithAuthenticatedUserAndBook() {
        UserContext.setUserId(42L);
        when(books.selectCount(any())).thenReturn(1L);
        var request = new UpdateProgressRequest(
                "epubcfi(/6/14)", BigDecimal.ZERO, 7, OffsetDateTime.now(ZoneOffset.UTC));
        var stored = new ReadingProgress();
        stored.setBookId(9L);
        stored.setSpineIndex(7);
        stored.setCfi(request.cfi());
        stored.setProgressPercent(request.progressPercent());
        stored.setClientUpdatedAt(request.clientUpdatedAt());
        when(progress.upsert(42L, 9L, request.cfi(), BigDecimal.ZERO, 7, request.clientUpdatedAt()))
                .thenReturn(stored);

        assertThat(service.updateProgress(9L, request).spineIndex()).isEqualTo(7);
    }

    @Test
    void rejectsForeignBookBeforeReadingOrWritingProgress() {
        UserContext.setUserId(43L);
        when(books.selectCount(any())).thenReturn(0L);
        var request = new UpdateProgressRequest(
                "epubcfi(/6/2)", BigDecimal.TEN, 1, OffsetDateTime.now(ZoneOffset.UTC));

        assertThatThrownBy(() -> service.updateProgress(9L, request))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(404));
        assertThatThrownBy(() -> service.getProgress(9L))
                .isInstanceOfSatisfying(BusinessException.class,
                        error -> assertThat(error.getCode()).isEqualTo(404));
        verifyNoInteractions(progress);
    }
}

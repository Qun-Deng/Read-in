package com.readingagent.modules.reading.service;

import com.readingagent.modules.reading.model.dto.UpdateProgressRequest;
import com.readingagent.modules.reading.model.dto.RecordSessionRequest;
import com.readingagent.modules.reading.model.dto.ReviewPeriod;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO;
import com.readingagent.modules.reading.model.vo.ReadingProgressVO;
import com.readingagent.modules.reading.model.vo.ReadingSessionVO;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import com.readingagent.modules.reading.model.vo.ReadingTotalsVO;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

public interface ReadingService {

    ReadingProgressVO updateProgress(Long bookId, UpdateProgressRequest request);

    ReadingProgressVO getProgress(Long bookId);

    ReadingSessionVO recordSession(Long bookId, RecordSessionRequest request);

    ReadingStatsVO getStats(ZoneId zone);

    ReadingTotalsVO getTotals(LocalDate startInclusive, LocalDate endInclusive);

    List<DailyReadingVO> getHeatmap(int days, ZoneId zone);

    ReadingPatternsVO getPatterns(ReviewPeriod period);
}

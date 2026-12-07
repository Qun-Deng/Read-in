package com.readingagent.modules.reading.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.reading.model.dto.ReviewPeriod;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import com.readingagent.modules.reading.service.ReadingService;
import com.readingagent.common.exception.BusinessException;
import jakarta.validation.Valid;
import java.time.DateTimeException;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reading/stats")
public class ReadingStatsController {
    private final ReadingService readingService;
    private final ZoneId defaultZone;

    public ReadingStatsController(ReadingService readingService,
                                  @Value("${reading.default-zone:Asia/Shanghai}") String defaultZone) {
        this.readingService = readingService;
        this.defaultZone = ZoneId.of(defaultZone);
    }

    /**
     * {@code tz} is the reader's IANA time zone. Sessions are stored by the reader's local
     * calendar day, so "today" has to be computed in that zone rather than the server's.
     */
    @GetMapping("/summary")
    public Result<ReadingStatsVO> summary(@RequestParam(required = false) String tz) {
        return Result.success(readingService.getStats(zone(tz)));
    }

    @GetMapping("/heatmap")
    public Result<List<DailyReadingVO>> heatmap(@RequestParam(defaultValue = "30") int days,
                                                @RequestParam(required = false) String tz) {
        return Result.success(readingService.getHeatmap(days, zone(tz)));
    }

    private ZoneId zone(String tz) {
        if (tz == null || tz.isBlank()) {
            return defaultZone;
        }
        try {
            return ZoneId.of(tz);
        } catch (DateTimeException e) {
            throw new BusinessException("tz must be a valid IANA time zone");
        }
    }

    @GetMapping("/patterns")
    public Result<ReadingPatternsVO> patterns(@Valid ReviewPeriod period) {
        return Result.success(readingService.getPatterns(period));
    }
}

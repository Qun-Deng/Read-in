package com.readingagent.modules.reading.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.reading.model.dto.ReviewPeriod;
import com.readingagent.modules.reading.model.vo.ReadingPatternsVO;
import com.readingagent.modules.reading.model.vo.DailyReadingVO;
import com.readingagent.modules.reading.model.vo.ReadingStatsVO;
import com.readingagent.modules.reading.service.ReadingService;
import jakarta.validation.Valid;
import java.util.List;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reading/stats")
public class ReadingStatsController {
    private final ReadingService readingService;

    public ReadingStatsController(ReadingService readingService) {
        this.readingService = readingService;
    }

    @GetMapping("/summary")
    public Result<ReadingStatsVO> summary() {
        return Result.success(readingService.getStats());
    }

    @GetMapping("/heatmap")
    public Result<List<DailyReadingVO>> heatmap(@RequestParam(defaultValue = "30") int days) {
        return Result.success(readingService.getHeatmap(days));
    }

    @GetMapping("/patterns")
    public Result<ReadingPatternsVO> patterns(@Valid ReviewPeriod period) {
        return Result.success(readingService.getPatterns(period));
    }
}

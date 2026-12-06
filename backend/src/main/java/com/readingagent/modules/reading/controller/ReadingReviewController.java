package com.readingagent.modules.reading.controller;

import com.readingagent.common.result.Result;
import com.readingagent.modules.reading.model.dto.ReviewPeriod;
import com.readingagent.modules.reading.model.vo.ReadingReviewVO;
import com.readingagent.modules.reading.service.ReadingReviewService;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reading/reviews")
public class ReadingReviewController {
    private final ReadingReviewService reviews;

    public ReadingReviewController(ReadingReviewService reviews) {
        this.reviews = reviews;
    }

    @PostMapping
    public Result<ReadingReviewVO> generate(@Valid @RequestBody ReviewPeriod period) {
        return Result.success(reviews.generate(period));
    }
}

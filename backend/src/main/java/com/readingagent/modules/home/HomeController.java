package com.readingagent.modules.home;

import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.result.Result;
import java.time.DateTimeException;
import java.time.ZoneId;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HomeController {
    private final HomeService homeService;
    private final ZoneId defaultZone;

    public HomeController(HomeService homeService, @Value("${reading.default-zone:Asia/Shanghai}") String defaultZone) {
        this.homeService = homeService;
        this.defaultZone = ZoneId.of(defaultZone);
    }

    /** {@code tz}: the reader's IANA zone, so "today" and the streak follow their calendar. */
    @GetMapping("/api/home")
    public Result<HomeVO> home(@RequestParam(required = false) String tz) {
        ZoneId zone = defaultZone;
        if (tz != null && !tz.isBlank()) {
            try {
                zone = ZoneId.of(tz);
            } catch (DateTimeException exception) {
                throw new BusinessException("tz must be a valid IANA time zone");
            }
        }
        return Result.success(homeService.home(zone));
    }
}

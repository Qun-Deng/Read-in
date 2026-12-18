package com.readingagent.common.security;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.readingagent.common.exception.BusinessException;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/** Bounded, node-local windows for requests that cannot rely on an authenticated reader. */
@Component
public class AuthRateLimiter {
    private static final Duration WINDOW = Duration.ofMinutes(1);
    private final Cache<String, Deque<Long>> attempts = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfterAccess(WINDOW)
            .build();
    private final int addressLimit;
    private final int accountLimit;
    private final Clock clock;

    @Autowired
    public AuthRateLimiter(@Value("${auth.rate-limit.address-per-minute:30}") int addressLimit,
                           @Value("${auth.rate-limit.account-per-minute:10}") int accountLimit) {
        this(addressLimit, accountLimit, Clock.systemUTC());
    }

    AuthRateLimiter(int addressLimit, int accountLimit, Clock clock) {
        this.addressLimit = Math.max(1, addressLimit);
        this.accountLimit = Math.max(1, accountLimit);
        this.clock = clock;
    }

    public void checkLogin(String address, String username) {
        admit("login:" + address, addressLimit);
        admit("account:" + username.strip().toLowerCase(Locale.ROOT), accountLimit);
    }

    public void checkRegistration(String address) {
        admit("register:" + address, addressLimit);
    }

    public void checkRenewal(Long userId) {
        if (userId == null) throw new BusinessException(401, "Unauthorized");
        admit("renew:" + userId, accountLimit);
    }

    private void admit(String key, int limit) {
        attempts.asMap().compute(key, (ignored, previous) -> {
            Deque<Long> window = previous == null ? new ArrayDeque<>() : previous;
            long now = clock.millis();
            long cutoff = now - WINDOW.toMillis();
            while (!window.isEmpty() && window.getFirst() <= cutoff) window.removeFirst();
            if (window.size() >= limit) throw new BusinessException(429, "认证请求过于频繁，请稍后再试");
            window.addLast(now);
            return window;
        });
    }
}

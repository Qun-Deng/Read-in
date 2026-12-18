package com.readingagent.common.security;

import com.readingagent.common.exception.BusinessException;
import java.time.Clock;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Per-user sliding-window rate limiter and concurrent-stream guard protecting LLM endpoints
 * against accidental floods and runaway concurrent SSE streams.
 */
@Component
public class AiRateLimiter {
    private static final long WINDOW_MS = 60_000L;

    public interface StreamPermit extends AutoCloseable {
        @Override
        void close();

        static StreamPermit noop() {
            return () -> {};
        }
    }

    private static final class UserBucket {
        final Deque<Long> timestamps = new ArrayDeque<>();
        int activeStreams;
    }

    private final ConcurrentHashMap<Long, UserBucket> buckets = new ConcurrentHashMap<>();
    private final boolean enabled;
    private final int maxRequestsPerMinute;
    private final int maxConcurrentStreams;
    private final Clock clock;
    @Autowired(required=false)
    private SharedAdmission shared;

    @Autowired
    public AiRateLimiter(
            @Value("${ai.rate-limit.enabled:true}") boolean enabled,
            @Value("${ai.rate-limit.max-requests-per-minute:20}") int maxRequestsPerMinute,
            @Value("${ai.rate-limit.max-concurrent-streams:3}") int maxConcurrentStreams) {
        this(enabled, maxRequestsPerMinute, maxConcurrentStreams, Clock.systemUTC());
    }

    AiRateLimiter(boolean enabled, int maxRequestsPerMinute, int maxConcurrentStreams, Clock clock) {
        this.enabled = enabled;
        this.maxRequestsPerMinute = Math.max(1, maxRequestsPerMinute);
        this.maxConcurrentStreams = Math.max(1, maxConcurrentStreams);
        this.clock = clock;
    }

    public void checkCurrentUserRequest() {
        Long userId = UserContext.getUserId();
        if (userId == null) throw new BusinessException(401, "Unauthorized");
        checkRequest(userId);
    }

    public void checkRequest(Long userId) {
        if (!enabled || userId == null) {
            return;
        }
        if (shared!=null) {
            shared.admit(userId,maxRequestsPerMinute,maxConcurrentStreams,false);
            return;
        }
        long now = clock.millis();
        UserBucket bucket = buckets.computeIfAbsent(userId, ignored -> new UserBucket());
        synchronized (bucket) {
            evictExpired(bucket, now);
            if (bucket.timestamps.size() >= maxRequestsPerMinute) {
                throw new BusinessException(429, "AI 请求过于频繁，请稍后再试");
            }
            bucket.timestamps.addLast(now);
        }
    }

    public StreamPermit acquireStream(Long userId) {
        if (!enabled || userId == null) {
            return StreamPermit.noop();
        }
        if (shared!=null) return shared.admit(userId,maxRequestsPerMinute,maxConcurrentStreams,true);
        long now = clock.millis();
        UserBucket bucket = buckets.computeIfAbsent(userId, ignored -> new UserBucket());
        synchronized (bucket) {
            evictExpired(bucket, now);
            if (bucket.activeStreams >= maxConcurrentStreams) {
                throw new BusinessException(429, "当前进行中的 AI 对话过多，请稍候再试");
            }
            if (bucket.timestamps.size() >= maxRequestsPerMinute) {
                throw new BusinessException(429, "AI 请求过于频繁，请稍后再试");
            }
            bucket.timestamps.addLast(now);
            bucket.activeStreams++;
        }
        AtomicBoolean released = new AtomicBoolean(false);
        return () -> {
            if (released.compareAndSet(false, true)) {
                synchronized (bucket) {
                    bucket.activeStreams = Math.max(0, bucket.activeStreams - 1);
                }
            }
        };
    }

    int activeStreams(long userId) {
        UserBucket bucket = buckets.get(userId);
        if (bucket == null) {
            return 0;
        }
        synchronized (bucket) {
            return bucket.activeStreams;
        }
    }

    private static void evictExpired(UserBucket bucket, long now) {
        long cutoff = now - WINDOW_MS;
        while (!bucket.timestamps.isEmpty() && bucket.timestamps.peekFirst() <= cutoff) {
            bucket.timestamps.removeFirst();
        }
    }
}

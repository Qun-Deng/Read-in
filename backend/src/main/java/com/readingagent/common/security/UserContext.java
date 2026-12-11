package com.readingagent.common.security;

import java.util.function.Supplier;

public final class UserContext {
    private static final ThreadLocal<Long> USER_ID = new ThreadLocal<>();

    private UserContext() {
    }

    public static void setUserId(Long userId) {
        USER_ID.set(userId);
    }

    public static Long getUserId() {
        return USER_ID.get();
    }

    public static void clear() {
        USER_ID.remove();
    }

    public static void runAs(Long userId, Runnable task) {
        Long previous = USER_ID.get();
        if (userId == null) {
            USER_ID.remove();
        } else {
            USER_ID.set(userId);
        }
        try {
            task.run();
        } finally {
            if (previous == null) {
                USER_ID.remove();
            } else {
                USER_ID.set(previous);
            }
        }
    }

    public static <T> T callAs(Long userId, Supplier<T> task) {
        Long previous = USER_ID.get();
        if (userId == null) {
            USER_ID.remove();
        } else {
            USER_ID.set(userId);
        }
        try {
            return task.get();
        } finally {
            if (previous == null) {
                USER_ID.remove();
            } else {
                USER_ID.set(previous);
            }
        }
    }
}

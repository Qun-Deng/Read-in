package com.readingagent.modules.auth.model.vo;

public record LoginResponse(String token, Long userId, String username, String nickname) {
}

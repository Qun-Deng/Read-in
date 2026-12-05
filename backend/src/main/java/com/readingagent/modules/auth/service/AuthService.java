package com.readingagent.modules.auth.service;

import com.readingagent.modules.auth.model.dto.RegisterRequest;

public interface AuthService {
    void register(RegisterRequest request);
}

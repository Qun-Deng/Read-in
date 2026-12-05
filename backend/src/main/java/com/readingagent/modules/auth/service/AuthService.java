package com.readingagent.modules.auth.service;

import com.readingagent.modules.auth.model.dto.RegisterRequest;
import com.readingagent.modules.auth.model.dto.LoginRequest;
import com.readingagent.modules.auth.model.vo.LoginResponse;
import com.readingagent.modules.auth.model.vo.UserInfoVO;

public interface AuthService {
    void register(RegisterRequest request);
    LoginResponse login(LoginRequest request);
    UserInfoVO currentUser();
}

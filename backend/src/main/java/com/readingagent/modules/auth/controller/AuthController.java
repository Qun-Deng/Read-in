package com.readingagent.modules.auth.controller;

import com.readingagent.common.result.Result;
import com.readingagent.common.security.AuthRateLimiter;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.auth.model.dto.RegisterRequest;
import com.readingagent.modules.auth.model.dto.LoginRequest;
import com.readingagent.modules.auth.model.vo.LoginResponse;
import com.readingagent.modules.auth.model.vo.UserInfoVO;
import com.readingagent.modules.auth.service.AuthService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.bind.annotation.RequestAttribute;
import com.readingagent.common.util.JwtUtil;
import io.jsonwebtoken.Claims;

@RestController
@RequestMapping("/api/auth")
public class AuthController {
    private final AuthService authService;
    private final JwtUtil jwt;
    private final AuthRateLimiter rateLimiter;

    public AuthController(AuthService authService, JwtUtil jwt, AuthRateLimiter rateLimiter) {
        this.authService = authService;
        this.jwt = jwt;
        this.rateLimiter = rateLimiter;
    }

    @PostMapping("/renew")
    public Result<String> renew(@RequestAttribute("verifiedLogin") Claims login) {
        rateLimiter.checkRenewal(UserContext.getUserId());
        authService.currentUser();
        return Result.success(jwt.renew(login));
    }

    @PostMapping("/register")
    public Result<Void> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        rateLimiter.checkRegistration(http.getRemoteAddr());
        authService.register(request);
        return Result.success();
    }

    @PostMapping("/login")
    public Result<LoginResponse> login(@Valid @RequestBody LoginRequest request, HttpServletRequest http) {
        rateLimiter.checkLogin(http.getRemoteAddr(), request.username());
        return Result.success(authService.login(request));
    }

    @GetMapping("/me")
    public Result<UserInfoVO> currentUser() {
        return Result.success(authService.currentUser());
    }
}

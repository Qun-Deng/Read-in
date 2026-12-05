package com.readingagent.modules.auth.service.impl;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.readingagent.common.exception.BusinessException;
import com.readingagent.common.util.JwtUtil;
import com.readingagent.common.security.UserContext;
import com.readingagent.modules.auth.mapper.UserMapper;
import com.readingagent.modules.auth.model.dto.RegisterRequest;
import com.readingagent.modules.auth.model.dto.LoginRequest;
import com.readingagent.modules.auth.model.vo.LoginResponse;
import com.readingagent.modules.auth.model.vo.UserInfoVO;
import com.readingagent.modules.auth.model.entity.User;
import com.readingagent.modules.auth.service.AuthService;
import java.nio.charset.StandardCharsets;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

@Service
public class AuthServiceImpl implements AuthService {
    private final UserMapper userMapper;
    private final PasswordEncoder passwordEncoder = new BCryptPasswordEncoder(10);
    private final JwtUtil jwtUtil;
    private final String dummyPasswordHash = passwordEncoder.encode("invalid-login-placeholder");

    public AuthServiceImpl(UserMapper userMapper, JwtUtil jwtUtil) {
        this.userMapper = userMapper;
        this.jwtUtil = jwtUtil;
    }

    @Override
    public UserInfoVO currentUser() {
        Long userId = UserContext.getUserId();
        if (userId == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        User user = userMapper.selectById(userId);
        if (user == null) {
            throw new BusinessException(401, "Unauthorized");
        }
        return new UserInfoVO(user.getId(), user.getUsername(), user.getNickname());
    }

    @Override
    public LoginResponse login(LoginRequest request) {
        User user = userMapper.selectOne(Wrappers.<User>lambdaQuery()
                .eq(User::getUsername, request.username()));
        String hash = user == null ? dummyPasswordHash : user.getPasswordHash();
        boolean matches = request.password().getBytes(StandardCharsets.UTF_8).length <= 72
                && passwordEncoder.matches(request.password(), hash);
        if (!matches || user == null) {
            throw new BusinessException("\u7528\u6237\u540d\u6216\u5bc6\u7801\u9519\u8bef");
        }
        return new LoginResponse(jwtUtil.generateToken(user.getId(), user.getUsername()),
                user.getId(), user.getUsername(), user.getNickname());
    }

    @Override
    public void register(RegisterRequest request) {
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72) {
            throw new BusinessException("Password must not exceed 72 UTF-8 bytes");
        }
        if (userMapper.selectCount(Wrappers.<User>lambdaQuery()
                .eq(User::getUsername, request.username())) > 0) {
            throw new BusinessException("Username already exists");
        }
        User user = new User();
        user.setUsername(request.username());
        user.setPasswordHash(passwordEncoder.encode(request.password()));
        user.setNickname(request.nickname());
        try {
            userMapper.insert(user);
        } catch (DuplicateKeyException exception) {
            // The unique constraint also covers concurrent registrations.
            throw new BusinessException("Username already exists");
        }
    }
}

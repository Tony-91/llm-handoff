package com.llmhandoff.auth;

import com.llmhandoff.auth.dto.AuthResponse;
import com.llmhandoff.auth.dto.LoginRequest;
import com.llmhandoff.auth.dto.RefreshRequest;
import com.llmhandoff.auth.dto.RegisterRequest;
import com.llmhandoff.auth.dto.UserResponse;
import com.llmhandoff.auth.security.JwtTokenProvider;
import com.llmhandoff.user.AuthProvider;
import com.llmhandoff.user.User;
import com.llmhandoff.user.UserRepository;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class AuthService {

    private final UserRepository userRepository;
    private final PasswordEncoder passwordEncoder;
    private final AuthenticationManager authenticationManager;
    private final JwtTokenProvider tokenProvider;
    private final RefreshTokenService refreshTokenService;

    public AuthService(UserRepository userRepository,
                       PasswordEncoder passwordEncoder,
                       AuthenticationManager authenticationManager,
                       JwtTokenProvider tokenProvider,
                       RefreshTokenService refreshTokenService) {
        this.userRepository = userRepository;
        this.passwordEncoder = passwordEncoder;
        this.authenticationManager = authenticationManager;
        this.tokenProvider = tokenProvider;
        this.refreshTokenService = refreshTokenService;
    }

    @Transactional
    public AuthResponse register(RegisterRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase();

        if (userRepository.existsByEmail(normalizedEmail)) {
            throw new IllegalArgumentException("Email is already in use: " + normalizedEmail);
        }

        User user = new User(
                normalizedEmail,
                request.username().trim(),
                passwordEncoder.encode(request.password()),
                AuthProvider.LOCAL,
                null
        );

        User savedUser = userRepository.save(user);
        String token = tokenProvider.generateTokenFromUserId(savedUser.getId(), savedUser.getEmail());
        String refreshToken = refreshTokenService.issueRefreshToken(savedUser);

        return new AuthResponse(token, refreshToken, UserResponse.fromEntity(savedUser));
    }

    @Transactional
    public AuthResponse login(LoginRequest request) {
        String normalizedEmail = request.email().trim().toLowerCase();

        Authentication authentication = authenticationManager.authenticate(
                new UsernamePasswordAuthenticationToken(normalizedEmail, request.password())
        );

        String token = tokenProvider.generateToken(authentication);
        User user = userRepository.findByEmail(normalizedEmail)
                .orElseThrow(() -> new IllegalArgumentException("User not found with email: " + normalizedEmail));
        String refreshToken = refreshTokenService.issueRefreshToken(user);

        return new AuthResponse(token, refreshToken, UserResponse.fromEntity(user));
    }

    @Transactional
    public AuthResponse refresh(RefreshRequest request) {
        User user = refreshTokenService.rotate(request.refreshToken());
        String token = tokenProvider.generateTokenFromUserId(user.getId(), user.getEmail());
        String newRefreshToken = refreshTokenService.issueRefreshToken(user);

        return new AuthResponse(token, newRefreshToken, UserResponse.fromEntity(user));
    }

    @Transactional
    public void logout(RefreshRequest request) {
        refreshTokenService.revoke(request.refreshToken());
    }
}

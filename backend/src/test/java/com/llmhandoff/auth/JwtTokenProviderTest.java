package com.llmhandoff.auth;

import com.llmhandoff.auth.security.JwtTokenProvider;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class JwtTokenProviderTest {

    private JwtTokenProvider tokenProvider;
    private final String secret = "LLMHandoffSecretKeyMustBeVeryLongForHS512AlgorithmSecurity20261008SecureKeyForAuth";
    private final long expirationMs = 3600000; // 1 hour
    private final long refreshExpirationMs = 2592000000L; // 30 days

    @BeforeEach
    void setUp() {
        tokenProvider = new JwtTokenProvider(secret, expirationMs, refreshExpirationMs);
    }

    @Test
    void generateAndValidateToken_success() {
        UUID userId = UUID.randomUUID();
        String email = "test@example.com";

        String token = tokenProvider.generateTokenFromUserId(userId, email);

        assertNotNull(token);
        assertTrue(tokenProvider.validateToken(token));
        assertEquals(userId, tokenProvider.getUserIdFromJWT(token));
    }

    @Test
    void validateToken_refreshToken_returnsFalse() {
        UUID userId = UUID.randomUUID();
        String refreshToken = tokenProvider.generateRefreshToken(userId);

        assertFalse(tokenProvider.validateToken(refreshToken));
    }

    @Test
    void getUserIdFromRefreshToken_success() {
        UUID userId = UUID.randomUUID();
        String refreshToken = tokenProvider.generateRefreshToken(userId);

        assertEquals(userId, tokenProvider.getUserIdFromRefreshToken(refreshToken));
    }

    @Test
    void getUserIdFromRefreshToken_accessToken_throws() {
        String accessToken = tokenProvider.generateTokenFromUserId(UUID.randomUUID(), "test@example.com");

        assertThrows(IllegalArgumentException.class, () -> tokenProvider.getUserIdFromRefreshToken(accessToken));
    }

    @Test
    void validateToken_invalidToken_returnsFalse() {
        assertFalse(tokenProvider.validateToken("invalid.token.signature"));
    }
}

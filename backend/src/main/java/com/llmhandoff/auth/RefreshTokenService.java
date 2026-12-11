package com.llmhandoff.auth;

import com.llmhandoff.auth.security.JwtTokenProvider;
import com.llmhandoff.user.User;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class RefreshTokenService {

    private final RefreshTokenRepository refreshTokenRepository;
    private final JwtTokenProvider tokenProvider;

    public RefreshTokenService(RefreshTokenRepository refreshTokenRepository,
                               JwtTokenProvider tokenProvider) {
        this.refreshTokenRepository = refreshTokenRepository;
        this.tokenProvider = tokenProvider;
    }

    /**
     * Issues a new refresh token for the user: generates the JWT, persists only its
     * SHA-256 hash, and returns the raw token (shown to the client exactly once).
     */
    @Transactional
    public String issueRefreshToken(User user) {
        String rawToken = tokenProvider.generateRefreshToken(user.getId());
        RefreshToken entity = new RefreshToken(
                user,
                hash(rawToken),
                tokenProvider.getRefreshTokenExpiresAt()
        );
        refreshTokenRepository.save(entity);
        return rawToken;
    }

    /**
     * Validates a presented refresh token and rotates it: the old token is revoked
     * and a new one is issued. Presenting an already-rotated token is treated as
     * theft — every active token for that user is revoked.
     *
     * @return the user the token belongs to; caller issues the new access token
     */
    @Transactional
    public User rotate(String rawToken) {
        UUID userId;
        try {
            userId = tokenProvider.getUserIdFromRefreshToken(rawToken);
        } catch (Exception ex) {
            throw new InvalidRefreshTokenException("Refresh token is invalid or expired");
        }

        RefreshToken stored = refreshTokenRepository.findByTokenHash(hash(rawToken))
                .filter(t -> t.getUser().getId().equals(userId))
                .orElseThrow(() -> new InvalidRefreshTokenException("Refresh token is invalid or expired"));

        if (stored.getRevokedAt() != null) {
            revokeAllForUser(userId);
            throw new InvalidRefreshTokenException("Refresh token reuse detected; all sessions revoked");
        }

        if (!stored.getExpiresAt().isAfter(Instant.now())) {
            throw new InvalidRefreshTokenException("Refresh token is invalid or expired");
        }

        stored.revoke();
        return stored.getUser();
    }

    @Transactional
    public void revoke(String rawToken) {
        refreshTokenRepository.findByTokenHash(hash(rawToken))
                .ifPresent(token -> {
                    if (token.getRevokedAt() == null) {
                        token.revoke();
                    }
                });
    }

    @Transactional
    public void revokeAllForUser(UUID userId) {
        List<RefreshToken> active = refreshTokenRepository.findByUserIdAndRevokedAtIsNull(userId);
        active.forEach(RefreshToken::revoke);
    }

    private String hash(String rawToken) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(rawToken.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 not available", ex);
        }
    }
}

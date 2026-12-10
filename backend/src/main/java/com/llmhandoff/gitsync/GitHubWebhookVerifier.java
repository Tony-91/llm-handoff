package com.llmhandoff.gitsync;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * Verifies GitHub webhook deliveries by recomputing the HMAC-SHA256 signature
 * GitHub sends in the X-Hub-Signature-256 header.
 */
@Component
public class GitHubWebhookVerifier {

    private static final Logger log = LoggerFactory.getLogger(GitHubWebhookVerifier.class);
    private static final String SIGNATURE_PREFIX = "sha256=";

    private final String secret;

    public GitHubWebhookVerifier(@Value("${app.github.webhook-secret:}") String secret) {
        this.secret = secret;
    }

    public boolean isValid(String rawBody, String signatureHeader) {
        if (secret == null || secret.isBlank()) {
            log.warn("GitHub webhook secret is not configured — rejecting webhook delivery");
            return false;
        }
        if (rawBody == null || signatureHeader == null || !signatureHeader.startsWith(SIGNATURE_PREFIX)) {
            return false;
        }
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            String expectedHex = HexFormat.of().formatHex(mac.doFinal(rawBody.getBytes(StandardCharsets.UTF_8)));
            String providedHex = signatureHeader.substring(SIGNATURE_PREFIX.length());
            return MessageDigest.isEqual(
                    providedHex.getBytes(StandardCharsets.UTF_8),
                    expectedHex.getBytes(StandardCharsets.UTF_8));
        } catch (GeneralSecurityException e) {
            log.error("Failed to verify GitHub webhook signature", e);
            return false;
        }
    }
}

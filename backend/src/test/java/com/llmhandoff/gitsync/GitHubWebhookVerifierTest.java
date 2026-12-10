package com.llmhandoff.gitsync;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;

class GitHubWebhookVerifierTest {

    private static final String SECRET = "test-webhook-secret";
    private static final String BODY = "{\"repository\":{\"full_name\":\"my-org/my-repo\"}}";

    private final GitHubWebhookVerifier verifier = new GitHubWebhookVerifier(SECRET);

    private String sign(String body, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return "sha256=" + HexFormat.of().formatHex(mac.doFinal(body.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void isValid_returnsTrueForCorrectSignature() throws Exception {
        assertTrue(verifier.isValid(BODY, sign(BODY, SECRET)));
    }

    @Test
    void isValid_returnsFalseForWrongSecret() throws Exception {
        assertFalse(verifier.isValid(BODY, sign(BODY, "different-secret")));
    }

    @Test
    void isValid_returnsFalseForTamperedBody() throws Exception {
        String signature = sign(BODY, SECRET);
        assertFalse(verifier.isValid(BODY + " ", signature));
    }

    @Test
    void isValid_returnsFalseForMalformedHeader() {
        assertFalse(verifier.isValid(BODY, "md5=abc123"));
        assertFalse(verifier.isValid(BODY, "sha256=not-hex!!"));
        assertFalse(verifier.isValid(BODY, null));
    }

    @Test
    void isValid_returnsFalseWhenSecretNotConfigured() throws Exception {
        GitHubWebhookVerifier unconfigured = new GitHubWebhookVerifier("");
        assertFalse(unconfigured.isValid(BODY, sign(BODY, SECRET)));
    }
}

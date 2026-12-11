package com.llmhandoff.gitsync;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.llmhandoff.idempotency.IdempotencyKey;
import com.llmhandoff.idempotency.IdempotencyService;
import com.llmhandoff.manifest.ManifestResponse;
import com.llmhandoff.project.Project;
import com.llmhandoff.project.ProjectResponse;
import com.llmhandoff.project.UpdateGitConfigRequest;
import jakarta.validation.Valid;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/v1")
public class GitSyncController {

    private static final String GITHUB_WEBHOOK_SCOPE = "github-webhook";

    private final GitSyncService gitSyncService;
    private final RepoInspectionService repoInspectionService;
    private final GitHubWebhookVerifier webhookVerifier;
    private final IdempotencyService idempotencyService;
    private final ObjectMapper objectMapper;

    public GitSyncController(GitSyncService gitSyncService,
                             RepoInspectionService repoInspectionService,
                             GitHubWebhookVerifier webhookVerifier,
                             IdempotencyService idempotencyService,
                             ObjectMapper objectMapper) {
        this.gitSyncService = gitSyncService;
        this.repoInspectionService = repoInspectionService;
        this.webhookVerifier = webhookVerifier;
        this.idempotencyService = idempotencyService;
        this.objectMapper = objectMapper;
    }

    /**
     * Configure GitHub repo settings for a project.
     */
    @PutMapping("/projects/{projectId}/git-config")
    public ResponseEntity<ProjectResponse> updateGitConfig(
            @PathVariable UUID projectId,
            @Valid @RequestBody UpdateGitConfigRequest request
    ) {
        Project updated = gitSyncService.updateGitConfig(projectId, request.repoIdentifier(), request.defaultBranch());
        return ResponseEntity.ok(ProjectResponse.from(updated));
    }

    /**
     * Trigger manual on-demand sync from GitHub.
     * Honors the Idempotency-Key header: a repeated key replays the stored
     * response instead of creating duplicate manifest rows.
     */
    @PostMapping("/projects/{projectId}/sync-git")
    public ResponseEntity<?> syncProjectFromGit(
            @PathVariable UUID projectId,
            @RequestHeader(value = "Idempotency-Key", required = false) String idempotencyKey
    ) {
        IdempotencyService.Claim claim = null;
        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            claim = idempotencyService.tryStart(idempotencyKey.trim(), "sync-git:" + projectId);
            if (claim.type() == IdempotencyService.ClaimType.REPLAY) {
                return replayResponse(claim.record());
            }
            if (claim.type() == IdempotencyService.ClaimType.IN_PROGRESS) {
                return ResponseEntity.status(HttpStatus.CONFLICT).build();
            }
        }

        try {
            ManifestResponse response = gitSyncService.syncProjectFromGit(projectId);
            if (claim != null) {
                idempotencyService.complete(claim.record(), HttpStatus.OK.value(), objectMapper.writeValueAsString(response));
            }
            return ResponseEntity.ok(response);
        } catch (JsonProcessingException e) {
            releaseClaim(claim);
            throw new IllegalStateException("Failed to serialize sync response", e);
        } catch (RuntimeException e) {
            releaseClaim(claim);
            throw e;
        }
    }

    /**
     * Auto-detect project descriptors in repository and generate candidate .llmhandoff.json draft.
     */
    @PostMapping("/projects/{projectId}/generate-manifest")
    public ResponseEntity<GeneratedManifestResponse> generateManifestFromRepo(
            @PathVariable UUID projectId,
            @RequestBody(required = false) GenerateManifestRequest request
    ) {
        GeneratedManifestResponse response = repoInspectionService.generateManifestFromRepo(projectId, request);
        return ResponseEntity.ok(response);
    }

    /**
     * GitHub webhook endpoint to handle push events automatically.
     * Verifies the X-Hub-Signature-256 HMAC before processing the payload.
     */
    @PostMapping("/webhooks/github")
    public ResponseEntity<?> handleGitHubWebhook(
            @RequestBody String rawBody,
            @RequestHeader(value = "X-Hub-Signature-256", required = false) String signature
    ) {
        if (!webhookVerifier.isValid(rawBody, signature)) {
            return ResponseEntity.status(HttpStatus.UNAUTHORIZED).build();
        }

        IdempotencyService.Claim claim = idempotencyService.tryStart(contentHash(rawBody), GITHUB_WEBHOOK_SCOPE);
        if (claim.type() == IdempotencyService.ClaimType.REPLAY) {
            return replayResponse(claim.record());
        }
        if (claim.type() == IdempotencyService.ClaimType.IN_PROGRESS) {
            return ResponseEntity.status(HttpStatus.CONFLICT).build();
        }

        GitSyncService.MapPayload payload;
        try {
            payload = objectMapper.readValue(rawBody, GitSyncService.MapPayload.class);
        } catch (JsonProcessingException e) {
            releaseClaim(claim);
            throw new IllegalArgumentException("Invalid webhook payload");
        }

        try {
            List<UUID> syncedProjects = gitSyncService.handleGitHubWebhook(payload);
            Map<String, Object> response = Map.of(
                    "status", "PROCESSED",
                    "syncedProjectCount", syncedProjects.size(),
                    "syncedProjectIds", syncedProjects
            );
            idempotencyService.complete(claim.record(), HttpStatus.OK.value(), objectMapper.writeValueAsString(response));
            return ResponseEntity.ok(response);
        } catch (JsonProcessingException e) {
            releaseClaim(claim);
            throw new IllegalStateException("Failed to serialize webhook response", e);
        } catch (RuntimeException e) {
            releaseClaim(claim);
            throw e;
        }
    }

    private String contentHash(String rawBody) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return "sha256:" + HexFormat.of().formatHex(digest.digest(rawBody.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("SHA-256 algorithm is unavailable", e);
        }
    }

    private ResponseEntity<String> replayResponse(IdempotencyKey record) {
        return ResponseEntity.status(record.getStatusCode())
                .contentType(MediaType.APPLICATION_JSON)
                .body(record.getResponseBody());
    }

    private void releaseClaim(IdempotencyService.Claim claim) {
        if (claim != null && claim.type() == IdempotencyService.ClaimType.EXECUTE) {
            idempotencyService.release(claim.record());
        }
    }
}

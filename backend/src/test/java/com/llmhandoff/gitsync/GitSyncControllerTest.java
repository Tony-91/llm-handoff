package com.llmhandoff.gitsync;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.llmhandoff.error.GlobalExceptionHandler;
import com.llmhandoff.idempotency.IdempotencyKey;
import com.llmhandoff.idempotency.IdempotencyService;
import com.llmhandoff.manifest.ManifestData;
import com.llmhandoff.manifest.ManifestResponse;
import com.llmhandoff.project.Project;
import com.llmhandoff.project.ProjectResponse;
import com.llmhandoff.project.UpdateGitConfigRequest;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import com.llmhandoff.auth.security.CustomUserDetailsService;
import com.llmhandoff.auth.security.JwtTokenProvider;
import org.springframework.test.web.servlet.MockMvc;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@WebMvcTest(GitSyncController.class)
@AutoConfigureMockMvc(addFilters = false)
@Import(GlobalExceptionHandler.class)
class GitSyncControllerTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private JwtTokenProvider jwtTokenProvider;

    @MockitoBean
    private CustomUserDetailsService customUserDetailsService;

    @Autowired
    private ObjectMapper objectMapper;

    @MockitoBean
    private GitSyncService gitSyncService;

    @MockitoBean
    private RepoInspectionService repoInspectionService;

    @MockitoBean
    private GitHubWebhookVerifier webhookVerifier;

    @MockitoBean
    private IdempotencyService idempotencyService;

    @Test
    @DisplayName("PUT /api/projects/{projectId}/git-config updates repository config")
    void updateGitConfig_success() throws Exception {
        UUID projectId = UUID.randomUUID();
        UpdateGitConfigRequest request = new UpdateGitConfigRequest("tonyortiz/my-app", "main");

        Project project = new Project("My App", "Test");
        project.setRepoIdentifier("tonyortiz/my-app");
        project.setDefaultBranch("main");
        project.setGitSyncStatus("ACTIVE");

        when(gitSyncService.updateGitConfig(eq(projectId), eq("tonyortiz/my-app"), eq("main"))).thenReturn(project);

        mockMvc.perform(put("/api/projects/{projectId}/git-config", projectId)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(request)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.repoIdentifier").value("tonyortiz/my-app"))
                .andExpect(jsonPath("$.defaultBranch").value("main"))
                .andExpect(jsonPath("$.gitSyncStatus").value("ACTIVE"));
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git triggers sync and returns 200 OK")
    void syncProjectFromGit_success() throws Exception {
        UUID projectId = UUID.randomUUID();
        ManifestData parsed = new ManifestData("1.0", null, null, null, null);
        ManifestResponse response = new ManifestResponse(UUID.randomUUID(), projectId, "1.0", parsed, "{}", Instant.now(), Instant.now());

        when(gitSyncService.syncProjectFromGit(projectId)).thenReturn(response);

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId.toString()))
                .andExpect(jsonPath("$.schemaVersion").value("1.0"));

        verify(idempotencyService, never()).tryStart(anyString(), anyString());
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git with Idempotency-Key executes and stores response")
    void syncProjectFromGit_withIdempotencyKey_executes() throws Exception {
        UUID projectId = UUID.randomUUID();
        ManifestData parsed = new ManifestData("1.0", null, null, null, null);
        ManifestResponse response = new ManifestResponse(UUID.randomUUID(), projectId, "1.0", parsed, "{}", Instant.now(), Instant.now());
        IdempotencyKey claimRecord = new IdempotencyKey("key-123", "sync-git:" + projectId);

        when(idempotencyService.tryStart("key-123", "sync-git:" + projectId))
                .thenReturn(new IdempotencyService.Claim(claimRecord, IdempotencyService.ClaimType.EXECUTE));
        when(gitSyncService.syncProjectFromGit(projectId)).thenReturn(response);

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId)
                        .header("Idempotency-Key", "key-123"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.projectId").value(projectId.toString()));

        verify(idempotencyService).complete(eq(claimRecord), eq(200), anyString());
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git replays stored response for repeated Idempotency-Key")
    void syncProjectFromGit_withIdempotencyKey_replays() throws Exception {
        UUID projectId = UUID.randomUUID();
        ManifestData parsed = new ManifestData("1.0", null, null, null, null);
        ManifestResponse response = new ManifestResponse(UUID.randomUUID(), projectId, "1.0", parsed, "{}", Instant.now(), Instant.now());
        String storedJson = objectMapper.writeValueAsString(response);

        IdempotencyKey record = new IdempotencyKey("key-123", "sync-git:" + projectId);
        record.setStatusCode(200);
        record.setResponseBody(storedJson);

        when(idempotencyService.tryStart("key-123", "sync-git:" + projectId))
                .thenReturn(new IdempotencyService.Claim(record, IdempotencyService.ClaimType.REPLAY));

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId)
                        .header("Idempotency-Key", "key-123"))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.projectId").value(projectId.toString()));

        verify(gitSyncService, never()).syncProjectFromGit(any());
        verify(idempotencyService, never()).complete(any(), eq(200), anyString());
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git returns 409 while same Idempotency-Key is in progress")
    void syncProjectFromGit_withIdempotencyKey_inProgress() throws Exception {
        UUID projectId = UUID.randomUUID();
        IdempotencyKey record = new IdempotencyKey("key-123", "sync-git:" + projectId);

        when(idempotencyService.tryStart("key-123", "sync-git:" + projectId))
                .thenReturn(new IdempotencyService.Claim(record, IdempotencyService.ClaimType.IN_PROGRESS));

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId)
                        .header("Idempotency-Key", "key-123"))
                .andExpect(status().isConflict());

        verify(gitSyncService, never()).syncProjectFromGit(any());
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git releases the idempotency claim when sync fails")
    void syncProjectFromGit_withIdempotencyKey_releasesOnFailure() throws Exception {
        UUID projectId = UUID.randomUUID();
        IdempotencyKey claimRecord = new IdempotencyKey("key-123", "sync-git:" + projectId);

        when(idempotencyService.tryStart("key-123", "sync-git:" + projectId))
                .thenReturn(new IdempotencyService.Claim(claimRecord, IdempotencyService.ClaimType.EXECUTE));
        when(gitSyncService.syncProjectFromGit(projectId))
                .thenThrow(new GitSyncException("File not found on GitHub"));

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId)
                        .header("Idempotency-Key", "key-123"))
                .andExpect(status().isBadRequest());

        verify(idempotencyService).release(claimRecord);
        verify(idempotencyService, never()).complete(any(), eq(200), anyString());
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/sync-git returns 400 when GitSyncException thrown")
    void syncProjectFromGit_error() throws Exception {
        UUID projectId = UUID.randomUUID();

        when(gitSyncService.syncProjectFromGit(projectId))
                .thenThrow(new GitSyncException("File not found on GitHub"));

        mockMvc.perform(post("/api/projects/{projectId}/sync-git", projectId))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("File not found on GitHub"));
    }

    @Test
    @DisplayName("POST /api/projects/{projectId}/generate-manifest inspects repo and returns candidate manifest")
    void generateManifestFromRepo_success() throws Exception {
        UUID projectId = UUID.randomUUID();
        ManifestData parsed = new ManifestData("1.0", null, null, null, null);
        GeneratedManifestResponse response = new GeneratedManifestResponse(
                "{\"schemaVersion\":\"1.0\"}",
                parsed,
                List.of("pom.xml"),
                Map.of("Language", "Java 21", "Framework", "Spring Boot 3.5.0")
        );

        when(repoInspectionService.generateManifestFromRepo(eq(projectId), any())).thenReturn(response);

        mockMvc.perform(post("/api/projects/{projectId}/generate-manifest", projectId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rawJson").value("{\"schemaVersion\":\"1.0\"}"))
                .andExpect(jsonPath("$.detectedFiles[0]").value("pom.xml"))
                .andExpect(jsonPath("$.summaryHighlights.Language").value("Java 21"));
    }

    @Test
    @DisplayName("POST /api/webhooks/github handles push payload")
    void handleGitHubWebhook_success() throws Exception {
        GitSyncService.MapPayload payload = new GitSyncService.MapPayload(
                new GitSyncService.WebhookRepository("tonyortiz/my-app"),
                "refs/heads/main"
        );

        UUID projectId = UUID.randomUUID();
        when(gitSyncService.handleGitHubWebhook(any(GitSyncService.MapPayload.class))).thenReturn(List.of(projectId));
        when(webhookVerifier.isValid(any(), any())).thenReturn(true);

        mockMvc.perform(post("/api/webhooks/github")
                        .header("X-Hub-Signature-256", "sha256=deadbeef")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(objectMapper.writeValueAsString(payload)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROCESSED"))
                .andExpect(jsonPath("$.syncedProjectCount").value(1));
    }

    @Test
    @DisplayName("POST /api/webhooks/github returns 401 when signature is invalid")
    void handleGitHubWebhook_invalidSignature() throws Exception {
        when(webhookVerifier.isValid(any(), any())).thenReturn(false);

        mockMvc.perform(post("/api/webhooks/github")
                        .header("X-Hub-Signature-256", "sha256=bad")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":{\"full_name\":\"tonyortiz/my-app\"}}"))
                .andExpect(status().isUnauthorized());

        verify(gitSyncService, never()).handleGitHubWebhook(any());
    }

    @Test
    @DisplayName("POST /api/webhooks/github returns 401 when signature header is missing")
    void handleGitHubWebhook_missingSignature() throws Exception {
        mockMvc.perform(post("/api/webhooks/github")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"repository\":{\"full_name\":\"tonyortiz/my-app\"}}"))
                .andExpect(status().isUnauthorized());

        verify(gitSyncService, never()).handleGitHubWebhook(any());
    }
}

# Problems & Solutions

Running log of problems found in this project and their fixes. Newest entries at the top. Status: `identified` → `in progress` → `fixed`.

---

## 2026-12-08 — Duplicate side effects on retried POST requests (idempotency)

**Status:** fixed — claim-first `Idempotency-Key` support on `POST /api/projects/{id}/sync-git`

**Problem:** `POST /api/projects/{id}/sync-git` inserts a new manifest row on *every* call. Retries (network timeout, double-click, GitHub webhook redelivery) create duplicates of identical data. POST is allowed to be non-idempotent, but duplicate side effects are almost never what anyone wants.

**Solution:** Client generates a UUID per logical action and sends it as an `Idempotency-Key` header. Server stores `key → response` on first execution; if the same key arrives again, it replays the stored response instead of re-executing. New action = new key = normal execution.

```mermaid
sequenceDiagram
    participant C as Client (App.js)
    participant S as Spring Boot
    participant DB as MySQL

    C->>S: POST /sync-git<br/>Idempotency-Key: uuid-1
    S->>DB: key uuid-1 seen before?
    DB-->>S: no
    S->>DB: fetch manifest + INSERT row
    S->>DB: store uuid-1 → response
    S-->>C: 200 OK + manifest

    Note over C,S: response lost / user retries
    C->>S: POST /sync-git<br/>Idempotency-Key: uuid-1 (same key)
    S->>DB: key uuid-1 seen before?
    DB-->>S: yes → stored response
    S-->>C: 200 OK + same manifest (no re-execution)

    Note over C,S: genuinely new action
    C->>S: POST /sync-git<br/>Idempotency-Key: uuid-2 (new key)
    S->>DB: key uuid-2 seen before?
    DB-->>S: no → execute normally

    Note over C,S: Same logical action → same idempotency key → execute at most once<br/>New logical action → new idempotency key → execute independently
```

**Implementation:** `com.llmhandoff.idempotency` package — `IdempotencyKey` entity + `idempotency_keys` table (Flyway V5, unique `(idempotency_key, scope)`), `IdempotencyService.tryStart()` claims the key via `INSERT` before executing (`EXECUTE` / `REPLAY` / `IN_PROGRESS` → 409), `complete()` stores the serialized response, `release()` deletes the claim on failure so retries run fresh. Wired into `GitSyncController.syncProjectFromGit`; reusable for other POST endpoints. The webhook path uses the same service with a SHA-256 hash of the raw payload as its idempotency key (see the 2026-12-10 entry above).

---

## 2026-12-08 — Unauthenticated GitHub webhook endpoint (security)

**Status:** fixed — HMAC-SHA256 signature verification on `POST /api/webhooks/github`

**Problem:** `POST /api/webhooks/github` is public (`permitAll` in `SecurityConfig`) and never verifies the `X-Hub-Signature-256` header — anyone can POST a fake `{"repository":{"full_name":"..."}}` body and trigger GitHub API calls, DB writes, and leak internal project UUIDs in the response.

**Solution:** Configure a shared secret, recompute `HMAC-SHA256(secret, rawBody)` on each request, constant-time compare against the header (`MessageDigest.isEqual`) — reject with `401` on mismatch before any processing. Optionally also check the push `ref` matches the project's `defaultBranch` and strip project IDs from the response.

```mermaid
flowchart LR
    A[POST /api/webhooks/github] --> B{X-Hub-Signature-256<br/>present?}
    B -- no --> Z[401 Unauthorized]
    B -- yes --> C[recompute HMAC-SHA256<br/>secret + raw body]
    C --> D{constant-time<br/>compare}
    D -- mismatch --> Z
    D -- match --> E{"Idempotency claim<br/>SHA-256(raw body)<br/>scope: github-webhook"}
    E -- EXECUTE --> F[parse payload<br/>handleGitHubWebhook]
    E -- REPLAY --> R[replay stored response]
    E -- IN_PROGRESS --> Q[409 Conflict]
    F --> G[200 OK]

    style Z fill:#fdd,stroke:#c00
    style Q fill:#ffd,stroke:#c90
    style R fill:#eef,stroke:#48c
    style G fill:#dfd,stroke:#0a0
```

**Implementation:** `GitHubWebhookVerifier` recomputes `HMAC-SHA256(app.github.webhook-secret, rawBody)` and constant-time compares (`MessageDigest.isEqual`) against `X-Hub-Signature-256`; controller rejects with 401 before parsing or claiming idempotency. Fails closed when `GITHUB_WEBHOOK_SECRET` is unset — set it to the secret configured in the GitHub repo's webhook settings. `GitSyncService.handleGitHubWebhook` now also skips projects whose `defaultBranch` doesn't match the push `ref`. Response still returns `syncedProjectIds`, safe now that only GitHub can call the endpoint.

**Idempotency:** After signature verification, the controller computes `SHA-256(rawBody)` and calls `IdempotencyService.tryStart(hash, "github-webhook")`. `EXECUTE` parses the payload and syncs matching projects, `REPLAY` returns the stored response without reprocessing, and `IN_PROGRESS` returns 409. Successful responses are stored with `complete()`; failures call `release()` so a retry can execute fresh. Webhook project syncs are all-or-nothing: a sync failure propagates, rolls back the transaction, releases the claim, and returns non-2xx so a redelivery can retry instead of replaying a partial `200`.

**Attack it prevents:**

```mermaid
sequenceDiagram
    participant Att as Attacker
    participant API as /api/webhooks/github
    participant GH as GitHub API
    participant DB as MySQL

    Att->>API: POST {"repository":{"full_name":"victim/repo"}}
    Note over API: today: no signature check
    API->>GH: fetchManifestContent (burns rate limit)
    API->>DB: INSERT manifest row
    API-->>Att: 200 + syncedProjectIds (leaks UUIDs)
```

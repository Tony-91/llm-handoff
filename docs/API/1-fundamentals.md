# POST Idempotency Fundamentals

## What idempotency means for POST

HTTP `POST` is allowed to be non-idempotent: calling it twice may create two resources or perform the same side effect twice. That is sometimes correct, but it becomes dangerous when the client does not know whether the first request succeeded.

A request can be retried because of:

- a network timeout after the server processed the request,
- a lost response,
- a double-click,
- a mobile app going offline and retrying later,
- a webhook provider redelivering the same event.

Without protection, each retry can create duplicate database rows or repeat other side effects.

**Idempotency for POST** means the client gives the server a way to recognize retries of the same logical operation, so the server can execute it at most once.

## The basic rule

```text
Same logical action  → same idempotency key  → execute at most once
New logical action   → new idempotency key   → execute independently
```

An idempotency key is not a secret and is not authentication. It is only an identifier that lets the server distinguish "the same operation again" from "a new operation."

## Client responsibility

The client should generate one key per logical operation and send it in the `Idempotency-Key` header.

```http
POST /api/projects/{projectId}/sync-git
Idempotency-Key: 7c9e6679-7425-40de-944b-e07fc1f90ae7
```

Recommended client behavior:

1. Generate a UUID when the user starts a logical action.
2. Reuse that UUID if the request fails and the user retries.
3. Generate a new UUID after the operation succeeds and the user intentionally performs the action again.
4. Treat `409 Conflict` as "this operation is already running."

In this project, `frontend/src/App.js` stores the key as `syncIdempotencyKey`. It is cleared after a successful sync, while failed attempts keep the same key for retry.

## Server responsibility

The server stores the result of the first successful execution. When the same key arrives again, it returns the stored response instead of executing the operation again.

The server also needs to handle concurrent duplicates:

| Situation | Meaning | Response |
|---|---|---|
| Key has never been seen | First execution | Execute normally |
| Key exists with a stored response | Completed retry | Replay stored response |
| Key exists without a response | Another request is still running | `409 Conflict` |
| Execution fails | Operation did not complete | Release the claim so a retry can run fresh |

## Claim-first implementation

This project uses a claim-first pattern:

1. Before doing real work, insert a placeholder row into `idempotency_keys`.
2. A unique database constraint on `(idempotency_key, scope)` guarantees only one request can win the claim.
3. The winning request receives `EXECUTE`.
4. If the operation succeeds, the server stores the HTTP status and serialized response body.
5. Future requests with the same key receive `REPLAY` and get the stored response.
6. If execution fails, the placeholder row is deleted so a later retry can start over.

The main pieces are:

- `IdempotencyKey` — JPA entity mapped to the `idempotency_keys` table.
- `IdempotencyKeyRepository` — Spring Data repository for claims.
- `IdempotencyService` — implements `tryStart`, `complete`, and `release`.
- `GitSyncController` — wires idempotency into `POST /api/projects/{projectId}/sync-git`.

The database table is created by Flyway migration `V5__create_idempotency_keys.sql` and has a unique key on `(idempotency_key, scope)`.

## Why scope matters

The uniqueness check is not just the client key; it is the pair:

```text
(idempotency_key, scope)
```

For manual project syncs, the scope is:

```text
sync-git:{projectId}
```

That means the same UUID can safely be used for two different projects without colliding. The scope separates "the same key for the same operation" from "the same key string used somewhere else."

## Request lifecycle

```mermaid
sequenceDiagram
    participant C as Client
    participant S as Spring Boot
    participant DB as MySQL

    C->>S: POST /sync-git<br/>Idempotency-Key: uuid-1
    S->>DB: INSERT claim (key, scope)
    DB-->>S: success → EXECUTE
    S->>DB: fetch manifest + INSERT manifest row
    S->>DB: UPDATE claim with status + response
    S-->>C: 200 OK + manifest

    Note over C,S: response lost / user retries
    C->>S: POST /sync-git<br/>Idempotency-Key: uuid-1
    S->>DB: INSERT claim fails — key exists
    DB-->>S: stored response found → REPLAY
    S-->>C: 200 OK + same manifest
```

## Endpoint implementation

`POST /api/projects/{projectId}/sync-git` accepts an optional `Idempotency-Key` header.

- If the header is absent or blank, the endpoint behaves normally without deduplication.
- If the header is present, the controller trims it and calls `IdempotencyService.tryStart(key, "sync-git:" + projectId)`.
- `REPLAY` returns the stored status code and JSON body without calling the sync service.
- `IN_PROGRESS` returns `409 Conflict`.
- `EXECUTE` performs the sync, serializes the response, and stores it with `complete()`.
- Runtime failures call `release()` so retries are not blocked by a stale claim.

## Webhook variant

GitHub webhooks do not send an `Idempotency-Key` header, so the server creates a deterministic key itself:

```text
idempotency_key = "sha256:" + SHA256(rawBody)
scope          = "github-webhook"
```

The webhook endpoint first verifies `X-Hub-Signature-256` with HMAC-SHA256, then claims the content hash. An identical redelivery produces the same hash and replays the stored response.

Webhook processing is all-or-nothing: if any project sync fails, the transaction rolls back, the claim is released, and the endpoint returns non-2xx so the delivery can be retried instead of replaying a partial success.

## Common pitfalls

- **Reusing a key for a genuinely new action** incorrectly replays the old response.
- **Generating a new key for every retry** does not prevent duplicates.
- **Treating the key as authentication** is wrong; it only identifies an operation.
- **Ignoring 409** can make the client think the operation failed when another request is still running.
- **Completing a claim for a failed operation** would replay failure forever; failed executions should release the claim instead.
- **No TTL yet:** if the process crashes after claiming but before completing or releasing, a stale `IN_PROGRESS` row can remain until manually cleaned up.

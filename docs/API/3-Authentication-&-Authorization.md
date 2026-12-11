# 🔐 Authentication & Authorization Design

How the application answers two questions: **who are you** (authentication) and **what may you do** (authorization).

## The two-token model

| Token | Lifetime | Purpose | Revocable |
|---|---|---|---|
| **Access token** (JWT) | 1 hour (`app.jwt.expiration-ms`) | Sent as `Bearer` on every API request | No — expires on its own |
| **Refresh token** (JWT + DB row) | 30 days (`app.jwt.refresh-expiration-ms`) | Used only at `POST /api/v1/auth/refresh` | Yes — `revoked_at` column |

Every login, register, and OAuth2 sign-in returns **both** tokens in `AuthResponse`:

```json
{
  "token": "eyJhbGciOi...",
  "refreshToken": "eyJhbGciOi...",
  "tokenType": "Bearer",
  "user": { "id": "...", "email": "...", "username": "...", "provider": "LOCAL" }
}
```

## Why two tokens

JWTs are a deliberate trade: **immediate revocation for zero-lookup verification**. A JWT is a self-contained signed string — the server verifies signature + expiry with no database hit, which keeps authenticated endpoints fast. The cost is that a stolen JWT cannot be revoked; the only mitigations are short expiry and rotating the signing secret (which kills *every* session).

The refresh token moves the long-lived credential into something revocable:

- **Access tokens stay short** (1h) — a leaked Bearer token has a small blast radius.
- **Refresh tokens are stateful** — each one is a row in `refresh_tokens` (Flyway `V6`), storing only a SHA-256 hash of the token, its expiry, and a `revoked_at` timestamp.
- **Rotation on every refresh** — `POST /auth/refresh` revokes the presented token and issues a new pair. The old token can never be used again.
- **Reuse detection** — presenting an already-rotated token means it was stolen (the legitimate client would have the newer one). `RefreshTokenService.rotate` revokes *all* of that user's active tokens and returns 401.
- **Real logout** — `POST /auth/logout` sets `revoked_at`; the session dies server-side immediately.

## Token type separation

Both tokens are JWTs signed with the same HS512 key, distinguished by a `type` claim (`access` / `refresh`). `JwtTokenProvider.validateToken` — used by `JwtAuthenticationFilter` — **rejects any token with `type=refresh`**, so a refresh token can never be used as a Bearer credential. `getUserIdFromRefreshToken` does the inverse check for the refresh endpoint.
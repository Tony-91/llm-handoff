## Phase 1: Fundamentals

- **HTTP protocol** — Client-server request/response over methods, status codes, headers. → Spring Boot on embedded Tomcat; `ResponseEntity` returns status codes in `AuthController`, `ProjectController`, `ManifestController`, `GitSyncController`.
- **REST principles** — Stateless, resource-based, uniform interface. → `SessionCreationPolicy.STATELESS` in `SecurityConfig.java:57`; resources like `/api/projects/{id}/manifest`; all controllers are `@RestController`.
- **JSON** — Text format for request/response bodies. → Jackson via `spring-boot-starter-web`; DTO records (`CreateProjectRequest`, `ManifestResponse`); `@RequestBody`/`@ResponseBody` everywhere.
- **API endpoints and resources** — URLs identifying resources/operations. → `POST /api/v1/auth/register|login`, `GET /api/v1/auth/me`, `POST/GET /api/v1/projects`, `GET /api/v1/projects/{id}`, `/api/v1/projects/{id}/manifest`, `/api/v1/health`.
- **HTTP methods** — GET read, POST create, PUT replace, PATCH partial, DELETE remove. → GET/POST/PUT used (`GitSyncController` uses `@PutMapping` for git-config); **PATCH and DELETE are missing** (no update/delete endpoints exist).
- **Status codes** — Semantic HTTP result codes. → 200 (`ResponseEntity.ok`), 201 with `Location` header (`ProjectController:34`), 400 (`GlobalExceptionHandler`), 401 (auth entry point `SecurityConfig:60`), 404 (`ProjectNotFoundException`/`ManifestNotFoundException` handlers), 500 (generic handler `GlobalExceptionHandler:87`); **403 missing** (no forbidden/role-denied path).

## Phase 2: API Design

- **Resource modeling** — Naming + hierarchy of resources. → `/api/v1/projects` with sub-resources `/manifest`, `/handoff-package`; action-style endpoints `/sync-git`, `/generate-manifest`, `/webhooks/github` are RPC-ish rather than pure REST.
- **Request/response design** — Typed DTOs in/out. → Records: `RegisterRequest`, `LoginRequest`, `CreateProjectRequest`, `UpdateGitConfigRequest`, `SaveManifestRequest` → `AuthResponse`, `ProjectResponse`, `ManifestResponse`, `HandoffPackageResponse`.
- **Query parameters and filtering** — `?key=value` filters on collections. → **Missing** — no `@RequestParam` anywhere; `GET /api/projects` returns everything.
- **Pagination** — offset/limit or cursor for large collections. → **Missing** — repositories return `List<>`; no `Pageable`/`Page`.
- **Sorting** — Client-controlled ordering. → Partial — only fixed `OrderByCreatedAtDesc` in `ProjectRepository`; no sort parameter.
- **API versioning** — v1 in URL/header to evolve API. → Implemented via URL path prefix — all controllers use `/api/v1/...` (`AuthController`, `ProjectController`, `ManifestController`, `GitSyncController`, `HealthController`); frontend `API_BASE = '/api/v1'`; security matchers updated. v2 would introduce a parallel `/api/v2` controller set alongside v1.
- **Error response formats** — Consistent error body shape. → `ErrorResponse` record (message, details, timestamp, errors list) + `GlobalExceptionHandler` `@RestControllerAdvice`.
- **Request validation** — Reject malformed input early. → `@Valid` + `jakarta.validation` (`@NotBlank`, `@Email`, `@Size`) on DTOs; violations → 400 via `MethodArgumentNotValidException` handler.

## Phase 3: Authentication & Authorization

- **Authentication vs authorization** — Who you are vs what you may do. → AuthN via JWT/OAuth2; authZ via ownership checks (`findByIdAndUserId` in `ProjectService`/`ManifestService`) — conflated but functional for a single-user-type app.
- **API keys** — Static secret per client. → **Missing**.
- **JWT** — Signed token carrying identity. → `JwtTokenProvider` (jjwt 0.12.6, HS512) + `JwtAuthenticationFilter`; frontend stores token in `localStorage` and sends `Bearer` header (`App.js:52`).
- **OAuth 2.0 flow** — Delegated login via provider. → `spring-boot-starter-oauth2-client`; GitHub + Google registrations in `application.properties`; `CustomOAuth2UserService` + `OAuth2AuthenticationSuccessHandler`; nginx proxies `/oauth2/` and `/login/oauth2/`.
- **RBAC** — Roles gate endpoints. → **Missing** — `UserPrincipal` hardcodes `ROLE_USER` for everyone (`UserPrincipal.java:37`); no `hasRole`/`hasAuthority` checks.
- **Session management** — Server-side session state. → Stateless JWT (`STATELESS` policy, CSRF disabled); OAuth2 login redirect flow is the only session-ish piece.
- **Token refresh** — Renew expired access tokens. → **Missing** — single 24h JWT (`app.jwt.expiration-ms=86400000`), no refresh token or endpoint.

## Phase 4: Database Integration

- **Connection pooling** — Reuse DB connections. → HikariCP via `spring-boot-starter-data-jpa` (Spring Boot default; no explicit pool config).
- **ORM vs raw SQL** — Object mapping vs hand-written SQL. → Spring Data JPA/Hibernate entities + derived-query repositories (`Project`, `Manifest`, `User`); `ddl-auto=validate`; no raw SQL.
- **Transaction management** — Atomic multi-step DB ops. → `@Transactional` on services (`ManifestService`, `ProjectService`, `AuthService`) with `readOnly=true` for reads.
- **Data validation** — Constraints at DB + app layer. → Bean validation on DTOs, JPA `@Column(nullable/unique/length)`, DB indexes; manifest JSON validated by parsing into `ManifestData` in `ManifestService:111`.
- **N+1 query problem** — Lazy loading causing query storms. → **Missing/not addressed** — `FetchType.LAZY` on `Project.user` and `Manifest.project`, no `@EntityGraph`/join fetch; works only because service methods stay transactional.
- **Database indexing** — Indexes for query performance. → `CREATE INDEX` on `projects.user_id`, `projects.repo_identifier`, `manifests.project_id`, `users.email` in Flyway migrations V2–V4.

## Phase 5: Error Handling & Validation

- **Global exception handling** — Centralized exception → response mapping. → `GlobalExceptionHandler` (`@RestControllerAdvice`) handling not-found, validation, illegal-arg, git-sync, no-resource, and generic exceptions.
- **Input validation** — Schema/type checks on input. → `@Valid` bean validation on all `@RequestBody` DTOs; `UUID` path variables type-checked by Spring.
- **Business logic validation** — Domain rules beyond syntax. → Email uniqueness check (`AuthService:40`), manifest JSON parse validation (`ManifestService:111`), project ownership checks.
- **Custom error responses** — Structured error body. → `ErrorResponse` record with message/details/timestamp/errors.
- **Logging errors** — Record failures for debugging. → SLF4J `logger.error` in generic handler and `JwtTokenProvider`; `log.warn` in `GitHubClient`.
- **Graceful degradation** — Partial failure still serves requests. → **Missing** — GitHub API failures surface as `GitSyncException` → 400; no fallback/circuit breaker.

## Phase 6: Testing

- **Unit testing** — Isolated component tests. → `ManifestServiceTest`, `ProjectServiceTest`, `AuthServiceTest`, `JwtTokenProviderTest`, `RepoInspectionServiceTest` with Mockito.
- **Integration testing** — Real DB/container tests. → `@SpringBootTest`-style tests + Testcontainers MySQL (`TestcontainersConfiguration`, `SecurityIntegrationTest`, `ActuatorIntegrationTest`); `@WebMvcTest` + MockMvc for controllers.
- **Contract testing** — Verify producer/consumer API agreement. → **Missing** — no Pact/Spring Cloud Contract.
- **Mocking dependencies** — Stub external collaborators. → `@MockitoBean` on services/providers in controller tests; Mockito `when()` throughout service tests.
- **Test coverage** — Measure % of code exercised. → **Missing** — tests exist and CI reports them, but no JaCoCo/coverage plugin in `pom.xml`.
- **API testing tools** — Postman collections, REST Assured. → MockMvc only; **no Postman/REST Assured** collections in repo.

## Phase 7: Documentation

- **OpenAPI/Swagger** — Machine-readable API spec. → **Missing** — no springdoc-openapi dependency or annotations.
- **API documentation tools** — Swagger UI etc. → **Missing**.
- **Endpoint documentation** — Describe each endpoint. → Partial — only Javadoc comments on `GitSyncController` methods; `AuthController`/`ProjectController`/`ManifestController` have none.
- **Request/response examples** — Sample payloads per endpoint. → **Missing** as docs (JSON examples exist implicitly in tests like `ManifestControllerTest:58`).
- **Authentication documentation** — How to authenticate. → Partial — README mentions GitHub OAuth login and Bearer token flow; no dedicated auth guide.
- **API versioning documentation** — Version policy docs. → Partial — `/api/v1` prefix is the de facto version; no written policy on when/how to cut v2.

## Phase 8: Performance & Security

- **API performance optimization** — Reduce latency/resource use. → `open-in-view=false`, `ddl-auto=validate`, DB indexes, percentile histograms on `http.server.requests`; otherwise minimal.
- **Caching strategies** — Store repeated results. → **Missing** — no `@Cacheable`/cache config (nginx caches only static assets).
- **Rate limiting** — Cap request frequency per client. → **Missing**.
- **Throttling** — Slow down abusive clients. → **Missing**.
- **API security best practices** — AuthN/Z, least privilege, secrets handling. → `SecurityFilterChain` whitelists only auth/webhook/health endpoints; BCrypt password hashing; non-root Docker user; env-var secrets; Prometheus port never published (`SecurityConfig:67` comment).
- **CORS** — Cross-origin browser policy. → `CorsConfigurationSource` bean in `SecurityConfig:81` — explicit origins (localhost:3000/80), methods, credentials; OPTIONS permitted.
- **HTTPS/TLS** — Encrypted transport. → Partial — nginx.conf honors `X-Forwarded-Proto` and README says TLS terminates at a host proxy in prod, but the repo's nginx listens on plain HTTP:80 and MySQL uses `useSSL=false`.
- **Input sanitization** — Strip/escape dangerous input. → Bean validation + Jackson parsing only; no explicit sanitizer/HTML-escaping layer.
- **SQL injection prevention** — Parameterized queries. → JPA/Hibernate derived queries throughout; no string-concatenated SQL.
- **XSS prevention** — Escape output rendered in browsers. → React's default escaping; no `dangerouslySetInnerHTML` in `frontend/src`.

## Phase 9: Production Readiness

- **CI/CD for APIs** — Automated build/test/deploy. → `.github/workflows/backend-tests.yml` runs `mvn test` on push/PR with test reporting; **no build/deploy stages**.
- **Environment configuration** — dev/staging/prod separation. → Env-var-driven `application.properties` (`${DB_URL:...}`, `${JWT_SECRET:...}`) + docker-compose; only `application.properties` + `application-test.properties` profiles — no staging/prod profile files.
- **Database migrations** — Versioned schema changes. → Flyway `V1`–`V4` migrations (`db/migration`, `db/vendor/mysql`), `baseline-on-migrate`, `ddl-auto=validate`.
- **API monitoring** — Track API health/usage. → Spring Actuator on port 8081 (`health,info,metrics,prometheus`), Micrometer `Counter`/`Timer` in `ManifestService`, Prometheus + Grafana compose services with provisioning.
- **Logging and observability** — Structured logs + metrics/dashboards. → SLF4J logging + Prometheus metrics pipeline (`prometheus/prometheus.yml`, `grafana/provisioning`, `docs/observability/`).
- **Health checks** — Liveness/readiness probes. → `/api/health` endpoint + Actuator health probes (`management.endpoint.health.probes.enabled=true`) + docker-compose `healthcheck` hitting `/actuator/health/readiness`.
- **Graceful shutdown** — Finish in-flight requests on stop. → **Missing** — plain `java -jar app.jar` entrypoint, no `server.shutdown=graceful` or lifecycle config.
- **Blue-green deployments** — Zero-downtime cutover. → **Missing** — single docker-compose stack.
- **Rollback strategies** — Revert bad releases safely. → **Missing** — Flyway is forward-only (no undo migrations); no rollback docs/runbook.

**Summary:** Strong coverage in fundamentals, validation, error handling, auth (JWT+OAuth2), DB migrations, and observability. Main gaps: pagination/query params, RBAC beyond a single role, token refresh, caching/rate limiting, OpenAPI docs, contract/coverage testing, graceful shutdown, and deployment strategies (blue-green/rollback).
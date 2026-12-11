# 💎 Persistence Design: Flyway, JPA, Spring Data, and Hibernate

How the application connects Java objects to database tables. Each layer has one job and hands off to the next.

## The four layers

| Layer | Job |
|---|---|
| **Flyway** | Owns the schema. Writes and runs the SQL migrations that create/alter tables. |
| **JPA `@Entity`** | Maps Java objects to tables. Tells the ORM how a class corresponds to a table. |
| **Spring Data JPA Repository** | Provides the repository interface. A `Repository extends JpaRepository<>` exposes CRUD methods that delegate to Hibernate. |
| **Hibernate** | Generates and executes the SQL. Turns object operations into actual queries against the database. |

## 1. Flyway SQL owns the schema

All table definitions live in Flyway migration scripts under `db/migration/` (vendor-specific variants under `db/vendor/mysql/`).

```text
V1__create_projects.sql
V2__create_manifests.sql
V3__add_git_sync_fields_to_projects.sql
V4__create_users_table.sql
V5__create_idempotency_keys.sql
```

Rules:

- Tables are **never** created by Hibernate (`ddl-auto` is not used to create schema).
- Schema changes are **versioned migrations**, not ad-hoc SQL or entity-driven auto-DDL.
- Hibernate only *validates* against the schema Flyway created.

## 2. `@Entity` maps Java objects to tables

Each domain class is annotated to describe its table mapping:

| Java | Database |
|---|---|
| `@Entity` class (`Project`) | Table (`projects`) |
| Field (`name`) | Column |
| Reference (`@ManyToOne`) | Foreign key / join |

For every application domain table, Flyway manages the schema and a JPA entity maps objects to that table.

Current mapping:

| Entity | Flyway migration | Repository |
|---|---|---|
| `Project` | `V1`, `V3` | `ProjectRepository extends JpaRepository` |
| `Manifest` | `V2` | `ManifestRepository extends JpaRepository` |
| `User` | `V4` | `UserRepository extends JpaRepository` |
| `IdempotencyKey` | `V5` | `IdempotencyKeyRepository extends JpaRepository` |

## 3. Spring Data JPA repository calls Hibernate

Repositories are interfaces extending `JpaRepository<,>` — no implementation is written:

```java
public interface ProjectRepository extends JpaRepository<Project, UUID> {
}
```

Spring Data JPA generates the implementation at runtime. Repository method calls are translated into JPA `EntityManager` calls, which delegate to the Hibernate provider.

## 4. Hibernate generates and executes the SQL

Hibernate reads the `@Entity` mappings, generates the SQL (INSERT, SELECT, UPDATE, DELETE), and executes it over JDBC. Services do not write SQL for normal CRUD.

## Request flow

```text
Controller
  → Service (@Transactional)
    → Repository method (Spring Data JPA)
      → EntityManager / JPQL (JPA API)
        → Hibernate generates SQL
          → JDBC → MySQL
```

```text
Flyway migration ──► table exists ──► Hibernate validates mapping ──► runtime queries
```

## Design rule

For every application domain table: **Flyway owns the schema, and a `@Entity` maps Java objects to that table.** Schema changes go through new migration versions; object changes go through entities and repositories.

## Derived query method names

Repository methods like `findByUserIdOrderByCreatedAtDesc(UUID userId)` contain no implementation — Spring Data JPA **parses the method name at startup** and generates the query. The grammar is `find...By<conditions>[OrderBy...]`, using keywords such as `And`, `Or`, `Not`, `Like`, `Between`, `In`, `OrderBy`, `Asc`/`Desc`, and `Top`/`First`.

Property names must match entity field names (camelCase), not column names. Invalid names fail fast at application startup. For queries too complex for keywords, use `@Query` with JPQL or native SQL.

Full keyword reference: [Spring Data JPA — Query Methods](https://docs.spring.io/spring-data/jpa/reference/repositories/query-methods.html)

# 💎 Request/Response design — typed DTOs

API boundaries never expose JPA entities directly. Every request body and response body is a **typed DTO** — an immutable `record` in a `dto` package — that exists only at the edge of the boundary (the controller).

**Lazy shells:** DTOs are dumb data carriers. They hold only fields, validation annotations, and a `fromEntity` factory — no business logic, no JPA annotations, no lazy-loading surprises. The entity stays an internal persistence concern; the DTO is the public contract.

**Least amount of info needed:** a DTO contains only the fields required to do the work — nothing more.

- `RegisterRequest` carries exactly `email`, `username`, `password` — the minimum to create an account. It does not include `id`, `createdAt`, or `provider` (server-assigned).
- `UserResponse` returns `id`, `email`, `username`, `provider` — and deliberately omits `password` and other internal fields.

**Why:** entities can contain sensitive fields, lazy associations, and schema details that should not leak to clients. A separate DTO per operation lets the API contract evolve independently of the database schema — adding a column does not automatically add it to every response.


# 💎 Request validation on a DTO

**Validate at the boundary, reject early, return a proper 400.** Rules live on the DTO, enforcement happens before any business logic runs:

```java
// DTO — rules declared once, enforced at the controller edge
public record RegisterRequest(
    @NotBlank String username,
    @Email String email,
    @Size(min = 8, max = 100) String password
) {}

// Controller — @Valid triggers validation before the method body runs
@PostMapping("/auth/register")
public UserResponse register(@Valid @RequestBody RegisterRequest req) { ... }
```

Bad input never reaches the service. A `@RestControllerAdvice` catches `MethodArgumentNotValidException` and returns `400 Bad Request` with a consistent error body:

```json
{
  "status": 400,
  "error": "Validation failed",
  "details": {
    "email": "must be a well-formed email address",
    "password": "size must be between 8 and 100"
  }
}
```

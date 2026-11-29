# ORM, Jakarta Persistence, and Hibernate: Who Does What

## The short version
- **ORM** is the idea.
- **Jakarta Persistence (JPA)** is the standard rulebook for that idea in Java.
- **Hibernate** is the engine that actually does the work.
- **Spring** connects everything and adds convenience on top.

## 1. ORM (Object-Relational Mapping): the concept
A technique, not a library. It connects two different worlds:

| Java world | Database world |
|---|---|
| Class (`Project`) | Table (`projects`) |
| Object / instance | Row |
| Field (`name`) | Column (`name`) |
| Reference (`project.getUser()`) | Foreign key + join (`user_id`) |

Goal: you work with objects, and the ORM writes the SQL for you.

## 2. Jakarta Persistence (`jakarta.persistence.*`): the specification
- A standard API: interfaces and annotations only, with no working engine.
- Defines how you describe the mapping: `@Entity`, `@Table`, `@Id`, `@Column`, `@ManyToOne`, `@JoinColumn`, `@PrePersist`, `@PreUpdate`.
- Defines how you work with entities: `EntityManager` (persist, find, merge, remove), JPQL queries, and lifecycle states (new, managed, detached, removed).

## 3. Hibernate (`org.hibernate.*`): the implementation
- The JPA provider. It reads your annotations and actually:
- generates and runs the SQL (CRUD),

## 4. Where Spring fits 
- **Spring Boot** auto-configures Hibernate, the datasource, and Flyway from `application.properties`.
- **Spring Data JPA** generates repository implementations (`ProjectRepository extends JpaRepository`).
- **`@Transactional`** (Spring) opens and closes the transaction that Hibernate works inside.
- **Flyway** (not ORM) owns the schema through SQL migrations, and Hibernate only validates against it.

## How it flows in llm-handoff
1. `ProjectController` (Spring Web) receives the request and calls `ProjectService`.
2. `ProjectService` runs a `@Transactional` method (Spring).
3. `projectRepository.save(project)` (Spring Data) calls `EntityManager.persist` (JPA API).
4. Hibernate (provider) turns that into `INSERT INTO projects ...` and sends it over JDBC to MySQL.
5. The `projects` table already exists because Flyway created it (`V1__create_projects.sql`).

## Trade-offs
- **Pro:** far less SQL boilerplate, you can navigate between related objects, changes save automatically.
- **Con:** hidden queries and complex reports often still need hand-written `@Query` or native SQL.

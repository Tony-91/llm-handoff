# Learning Notes

Running log of API/backend concepts picked up while working on this project. Newest entries at the top.

---

## 2026-12-08 — Lazy Loading (JPA/Hibernate)

When `findAll()` runs, Hibernate executes one `SELECT` for the projects and, for each row, attaches a hollow **proxy** for the `user` association — a shell containing only the user ID, built from the `user_id` foreign key already in hand, so no extra query. Calling `project.getUser()` just returns that proxy instantly at zero DB cost; the real `SELECT` on `users` fires only when you first touch actual data like `getEmail()`, and once loaded the proxy is filled and cached — every subsequent access is free. Net result: associations you never use cost nothing, and each one you do use costs exactly one query per entity (the N+1 pattern when it happens inside a loop).

**In this codebase:** `Project.user` and `Manifest.project` are `FetchType.LAZY`; `spring.jpa.open-in-view=false` closes the session after the service layer, so DTOs like `ProjectResponse.from()` must never touch lazy associations — which they don't.

# Manifest Lifecycle: From Repo Inspection to Handoff Markdown

This document follows a manifest through its three stages. At each stage it shows which objects are created, what each one is used for, and when it is discarded.

The design rule behind the whole flow: **the database stores only the raw JSON string (`manifests.raw_content`). `ManifestData` is a short-lived view of that string, rebuilt whenever the backend needs to read it.** See [ADR-001](Architecture-Decision-Record/ADR-001-dual-stage-json-storage.md) for why.

## Overview

```
GitHub repo ──► POST /generate-manifest ──► ManifestData #1 ──► rawJson ──► textarea (draft)
                                                                              │ user edits
                                                                              ▼
                                            JSON.parse check (browser, every keystroke)
                                                                              │
                                                                              ▼
                POST /manifest ──► ManifestData #2 (validation) ──► raw string stored verbatim
                                                                              │
                                                                              ▼
GET /handoff-package ──► latest raw_content ──► ManifestData #3 ──► renderMarkdownPrompt ──► clipboard
```

| Stage | Endpoint | Object created | Lives | Persisted? |
|---|---|---|---|---|
| 1. Generate draft | `POST /api/projects/{id}/generate-manifest` | `ManifestData` #1 | One request | No |
| 2a. Edit (browser) | none | JS object from `JSON.parse` | One keystroke | No |
| 2b. Save | `POST /api/projects/{id}/manifest` | `ManifestData` #2, `Manifest` entity | One request | Only `raw_content` (as a new row) |
| 3. Export | `GET /api/projects/{id}/handoff-package` | `ManifestData` #3 | One request | No |

## Stage 1: Generate a draft from the repo

**Code:** `GitSyncController.generateManifestFromRepo` calls `RepoInspectionService.generateManifestFromRepo`.

1. Works out the repo and branch: uses the values in the request body if given, otherwise the project's saved `repoIdentifier` / `defaultBranch`, and finally falls back to `main`. If no repo is configured, it throws `GitSyncException`.
2. `GitHubClient.fetchFileTree` lists the repo's paths. The service then fetches each known descriptor file that exists:
   - JVM: `pom.xml`, `backend/pom.xml`, `server/pom.xml`, `api/pom.xml`, `build.gradle`, `build.gradle.kts`
   - Node: `package.json`, `frontend/`, `client/`, `web/`, `app/package.json`
   - Containers: `docker-compose.yml`/`.yaml`, `compose.yaml`, `Dockerfile` variants
   - Python / Rust / Go: `requirements.txt`, `pyproject.toml`, `Pipfile`, `Cargo.toml`, `go.mod`
   - `README.md`
3. `buildManifestFromInspection` reads those files (for example, dependencies in the pom or scripts in package.json) and builds **`ManifestData` #1**: `schemaVersion "1.0"`, `ProjectInfo`, `EnvironmentInfo`, `commands`, and `ProjectContext`. If nothing matches, fields are set to `"Not detected"` rather than guessed.
4. Jackson serializes it to pretty-printed JSON (`rawJson`).
5. The response is a `GeneratedManifestResponse`:
   - `rawJson`: the draft text. **The frontend puts this into the textarea.**
   - `manifestData`: the same object, serialized again as nested JSON. The frontend currently ignores it.
   - `detectedFiles`, `summaryHighlights`: shown in the UI as "what we found".

**Nothing is written to the database.** Once the response is sent, `ManifestData` #1 is no longer referenced and gets garbage-collected. If the user never saves, the draft exists only in browser state.

## Stage 2: Edit and save

### 2a. Browser-side syntax check (`App.js`)

- Each change to the textarea calls `handleRawJsonChange` → `validateJson`. That runs `JSON.parse(text)` and accepts the text only if the result is a non-null object.
- This is a **syntax check only**. It does not check field names or types. The parsed JS object is thrown away; only the `isJsonValid` flag is kept, and it enables or disables the Save button.
- Uploading a file goes through the same check (`handleFileUpload`).

### 2b. Server-side save (`ManifestService.saveManifest`)

1. The frontend sends `{ "content": "<textarea text exactly as typed>" }`. `SaveManifestRequest` rejects a blank `content` with a 400 (`@NotBlank`).
2. The ownership check loads the `Project` by id and the user's id (otherwise it returns a 404).
3. `parseManifestData(content)` builds **`ManifestData` #2** with Jackson. This step:
   - **rejects** malformed JSON or wrong types (for example, `commands` sent as an array). The resulting `IllegalArgumentException` → `GlobalExceptionHandler` → 400.
   - **ignores** unknown keys (`@JsonIgnoreProperties(ignoreUnknown = true)`).
   - **does not require** any field. Missing fields simply become `null`.
   - gives the service `schemaVersion` (default `"1.0"` when missing), which is stored in its own column.
4. A new `Manifest` entity is created with the **original string** (`request.content()`, not a re-serialized `ManifestData`) and saved. Hibernate inserts **a new row** into `manifests`. Earlier saves are kept, so every save is a version snapshot.
5. The response is a `ManifestResponse` that contains both `rawContent` and `parsedData` (`ManifestData` #2). After that, #2 is discarded.

**Why store the raw string instead of re-serializing #2?** The user's exact text is kept: key order, formatting, and any extra keys the current schema doesn't know about yet. If a later version of `ManifestData` adds those fields, the old rows already contain them.

## Stage 3: Build the handoff package

**Code:** `ManifestController.getHandoffPackage` calls `ManifestService.generateHandoffPackage` (read-only transaction).

1. Ownership check → `Project`.
2. `manifestRepository.findTopByProjectIdOrderByCreatedAtDesc` loads **only the most recent row**. If there is none, it throws `ManifestNotFoundException` → 404.
3. `parseManifestData(raw_content)` builds **`ManifestData` #3**.
4. `renderMarkdownPrompt(project, data)` walks the record and appends Markdown sections, **skipping any that are null or empty**:
   - `# Project Context: <project.name>` (the name comes from the `Project` entity, not the manifest)
   - `## Overview`: `data.project.description`, or `project.description` if `data.project` is missing
   - `## Tech Stack & Environment`: language, framework, database, build tool, runtime
   - `## Setup & Commands`: every key/value in `commands`
   - `## Architecture`, `## Key Architectural Decisions`, `## Development Rules`, `## Open Questions`: from `context`
5. Returns `HandoffPackageResponse(projectId, projectName, markdownPrompt, generatedAt)`. The frontend (`handleCopyHandoffPackage`) copies `markdownPrompt` to the clipboard.

The Markdown is **never stored**. It is rebuilt from the latest `raw_content` on every request, so changes to the renderer apply to old manifests too. `GET /manifest` follows the same read path (latest row → parse) but returns the JSON instead of Markdown.

## Things to keep in mind

- **Three Java objects for one manifest, and none of them persisted.** `raw_content` is the single source of truth, and `ManifestData` is rebuilt whenever it's needed.
- **The validation is lenient.** Jackson enforces JSON syntax and types, not required fields. A manifest like `{}` saves fine and renders only the heading (plus the project's own description, if it has one). Stricter rules would need Bean Validation on `ManifestData` or an explicit check in `saveManifest`.
- **Unknown keys survive storage but don't appear in output.** They stay in `raw_content` but are dropped on parse, so they never reach the Markdown until `ManifestData` and `renderMarkdownPrompt` know about them.
- **Every save adds a row; nothing updates in place.** Reads always take the newest row by `created_at`.
- **The browser check is a convenience only.** The server repeats the check on save because the API can be called without the UI.

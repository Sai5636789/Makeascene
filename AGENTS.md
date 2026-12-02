# AGENTS.md — SceneMind AI engineering instructions

Read this before modifying anything in this repository. These rules are
persistent; they outlive any single work session.

## Project

**Repository:** https://github.com/Sai5636789/Makeascene ("Makeascene" is the repo name; SceneMind AI is the project name). No push without Sai's per-step approval.

SceneMind AI is an MCP-powered agentic AI platform for interactive 3D scene
generation, spatial reasoning, and real-time editing. Stack: Angular +
Three.js frontend, Java 21 Spring Boot backend, Spring AI, PostgreSQL with
JSONB, Redis, Ollama (host), genuine MCP Java server + client, Docker Compose.
No AWS, no paid APIs.

## Stack and versions (pinned — verify compatibility before changing)

- Java 21 (Temurin 21.0.13.1 in the build VM; `JAVA_HOME=/home/hatch/.local/jdk21` there)
- Spring Boot 3.4.5 + Spring AI 1.0.1 via the `spring-ai-bom` (Spring AI 1.0.x
  pairs with Boot 3.4.x; Spring AI 2.x requires Boot 4 — do not mix)
- MCP Java SDK 0.11.0, overridden in `backend/pom.xml`: Spring AI 1.0.x
  pins the SDK at 0.10.0, whose WebMVC transport is SSE-only; the
  Streamable HTTP server transport needs 0.11.0. Do not drop the override
  without re-verifying the MCP tests.
- Flyway 11.16.0 + `flyway-database-postgresql` (Flyway 10 rejects
  PostgreSQL 16 — do not use 10)
- PostgreSQL 16, Redis 7, Ollama model `qwen2.5:7b` (provisional until a
  tool-call round-trip is verified on the Mac)

## Layout

- `backend/` — Spring Boot app (`com.scenemind`: auth, projects, scenes,
  assets, spatial, agent, mcp, realtime, common, configuration). The MCP
  server is integrated in the backend (Streamable HTTP at `/mcp`, 8 scene
  tools in `mcp/SceneMcpTools.java`, wired in `mcp/McpServerConfig.java`).
  There is no separate `mcp-server/` module anymore (removed when the
  integrated server landed; the old stdio `ping`/`scene.validate` tools
  are superseded — `validate_layout` folds in `scene.validate`).
- `frontend/` — Angular app (separate owner)
- `infrastructure/docker-compose.yml` — postgres, redis, backend, frontend
- `shared-contracts/scene-schema.json` — the scene contract (see below)
- `docs/` — `architecture.md`, `scene-schema.md`

## Rules

- **Verify before claiming.** Run the build and tests after each chunk.
  Never claim a feature works until it has been exercised. Never fabricate
  test counts or results. Never silently skip a failing test.
- **No placeholders, no fake features.** No simulated users, no hardcoded
  responses as substitutes for functional features. Seed/demo data is fine
  and must be labeled as seed data. Unimplemented controls are DISABLED,
  never presented as functional.
- **Feature-based commits only — never "Day 1"/"Day N" labels** in commits,
  branch names, repo files, or updates. Small, meaningful commits.
  Feature branch → PR → merge to main on GitHub; no fake history.
- **Scene schema is a fixed contract.** `shared-contracts/scene-schema.json`
  (mirrored in `backend/src/main/resources/scene-schema.json`) is authoritative. Do
  not change the wire format without changing the JSON schema, the TS types,
  and the backend validator together. Scene state lives in PostgreSQL JSONB.
  Revision starts at 0, increments server-side on every save; a save with a
  stale revision gets 409 Conflict. Every save writes a `scene_versions` row.
- **Backend enforces authorization.** Project/scene isolation is enforced in
  services (owner checks), not just in the frontend. Cross-owner access has
  dedicated tests.
- **Secrets.** Never hardcode secrets. Config comes from environment
  variables (see `.env.example`). Never log credentials or tokens. The dev
  JWT secret in `application.yml` is dev-only.
- **Migrations.** Database changes go through Flyway migrations, never
  ad-hoc DDL. UUID PKs, FKs, indexes, `created_at`/`updated_at` timestamps.
- **MCP is genuine, not faked.** The MCP server is a real Spring AI MCP
  server over Streamable HTTP at `/mcp`, integrated in the backend; tools
  call the same `SceneDomainService` the REST controllers use. `/mcp`
  requires the same JWT as the REST API; the authenticated user is captured
  into the MCP transport context (tools take no `userId`). Claim only what
  the client-lists-tools and verification-sequence tests prove. Spring AI
  1.0.1 only auto-configures the SSE transport, so the server is hand-wired
  in `McpServerConfig` and both MCP server auto-configurations are excluded
  in `application.yml` — do not re-enable them.
- **Ollama fails soft.** Ollama runs on the host, not in Compose. If it is
  unreachable, the chat path returns 503 with a clear message and health
  reports `ollama: DOWN` — everything else keeps working.
- **Frontend verification.** Verify frontend changes by rendering the app in
  a real browser (screenshot + console + main flows), never build/tests
  alone — the SyncSpace zone.js lesson: Angular needs zone.js with
  `provideZoneChangeDetection`, and endpoint-only checks missed a blank
  white page for days.

## Commands

- Backend: `cd backend && ./mvnw test` / `./mvnw spring-boot:run`
- MCP verification: `cd backend && ./mvnw -Dtest=McpVerificationClientTest test`
- Full stack (Mac): `docker compose -f infrastructure/docker-compose.yml up --build`
  (Ollama must already run on the host: `ollama serve` + `ollama pull qwen2.5:7b`)
- Known environment limits: Docker containers cannot run in the build VM
  (`setns: operation not permitted`), so `docker compose up` is validated by
  YAML parsing there and verified live on Sai's Apple Silicon Mac. Java TCP
  to 127.0.0.1 is intercepted in the VM — use `::1` for Postgres/Redis and
  `-Djava.net.preferIPv6Addresses=true` (in `backend/.mvn/jvm.config` and
  the surefire `argLine`). Maven runs as root in the VM with proxy settings
  at `/root/.m2/settings.xml`; use the Temurin JDK, not the system JDK
  (its truststore symlink is broken after VM resets).
- Tests use the real local Postgres (`scenemind` db) with `@Transactional`
  rollback. Testcontainers is NOT available (Docker blocked) — do not use it.

## Demo account (seeded on first start, idempotent)

- Email `demo@scenemind.local`, password `DemoPass123!`
- Project "Demo Studio", scene "Studio Scene" (7 procedural primitives).
  Seeder: `backend/.../configuration/DemoSeeder.java`, skipped under the
  `test` profile. Disable with `DEMO_SEED_ENABLED=false`.

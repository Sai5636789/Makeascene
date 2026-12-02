# PROGRESS — SceneMind AI backend

Target repo: https://github.com/Sai5636789/Makeascene (public, empty;
local-only build — pushes happen on Sai's approval, same gate as SyncSpace).
Branch: `feature/backend-foundation`. No push has been made.

## What works (verified 2026-11-30)

- **Backend boots and serves** (live `spring-boot:run` run, port 8080):
  `GET /api/v1/health` → `{"status":"UP","postgres":"UP","redis":"UP","flyway":"UP","ollama":"DOWN: ..."}`;
  `GET /actuator/health` → `{"status":"UP"}`.
- **Flyway V1** applied: `users, projects, scenes, assets, scene_versions,
  agent_runs, agent_tool_calls` (UUID PKs, FKs, indexes, JSONB `state`).
- **Auth:** register/login (BCrypt + JWT, 8h TTL), `GET /api/v1/auth/me`;
  duplicate register → 409, wrong password → 401, unauthenticated → 403.
- **Projects CRUD** (owner-scoped; cross-owner access → 404).
- **Scenes CRUD + save:** create starts at revision 0 with an empty scene
  document; PUT of the full document validates against the JSON Schema,
  bumps revision server-side, writes a `scene_versions` row; stale revision
  → 409; invalid document / sceneId mismatch → 400. Verified live:
  save rev 0 → 1, replay of rev 0 → 409, 2 version rows.
- **Assets:** POST/GET metadata rows (name/type/url); no file upload yet.
- **Demo seed (live-verified):** first boot created demo user
  `demo@scenemind.local` / `DemoPass123!`, project "Demo Studio", scene
  "Studio Scene" (revision 0) with 7 objects — Floor (plane 10×10),
  Table (box, wood #8b5a2b), Chair Left, Chair Right (boxes), Column
  (cylinder, grey), Decor Sphere (blue, on the table), Roof Cone (orange);
  directional light [5,8,5] with shadows, ambient 0.6, grid visible/20.
  Login as demo, `GET /api/v1/projects` lists Demo Studio, scene GET
  returns all 7 objects. Seeder is idempotent and skipped under `test`.
  (Dev DB was reset to empty after verification so the next boot re-seeds
  cleanly at revision 0.)
- **MCP (genuine, integrated):** Streamable HTTP server at `POST/GET/DELETE
  /mcp`, served by the backend itself (no separate jar/process — the stdio
  `mcp-server` module was removed). 8 tools — `get_scene_context`,
  `search_assets`, `create_room`, `add_object`, `update_object`,
  `remove_object`, `validate_layout`, `save_scene` — all delegating to the
  same `SceneDomainService` the REST controllers use; JWT required, the
  authenticated user is captured into the MCP transport context (tools take
  no `userId`); stale `expectedRevision` → structured `STALE_REVISION`
  error with `currentRevision`. `GET /api/v1/mcp/tools` lists the same 8
  from the server's live tool registry. `validate_layout` folds in the
  former `scene.validate` (schema re-check + spatial validation).
  Verified live and by `McpVerificationClientTest` (10-step sequence over
  the real protocol). Full tool schemas + examples: `docs/mcp-tools.md`.
- **Agent/Ollama fail-soft:** `POST /api/v1/agent/chat` → 503 with a clear
  message while Ollama is unreachable; nothing else breaks.
- **WebSocket:** STOMP `/ws` configured; CONNECT requires a JWT
  (whitespace-trimmed Bearer); unauthenticated CONNECT is rejected.
  No business events yet — handshake only.
- **Compose:** `infrastructure/docker-compose.yml` validated by YAML
  parsing only (see Known issues).

## Tests — 15/15 passing

`cd backend && ./mvnw test` — **Tests run: 15, Failures: 0, Errors: 0,
Skipped: 0. BUILD SUCCESS.**

| Test class | Tests | Covers |
|---|---|---|
| `FlywayMigrationTest` | 1 | All 7 tables exist, Flyway history, `scenes.state` is JSONB |
| `AuthAndProjectTest` | 5 | Register/login, duplicate 409, unauth 403, wrong password 401, cross-owner 404 |
| `SceneApiTest` | 5 | Create/get/save rev 0→1 + version rows, stale 409, invalid 400, sceneId mismatch 400, asset create |
| `HealthEndpointTest` | 2 | Health endpoint (postgres/redis UP, ollama DOWN), actuator health |
| `McpClientListsToolsTest` | 1 | Client lists `scene.validate` + `ping` from the real server jar |
| `OllamaFailSoftTest` | 1 | Chat → 503 while Ollama is unreachable |

## Bugs found and fixed during verification

1. **JSONB mapping:** Hibernate sent `state` as `varchar` → Postgres
   rejected it (`column "state" is of type jsonb but expression is of type
   character varying`), which broke the first live boot (seeder). Fixed with
   `@JdbcTypeCode(SqlTypes.JSON)` on `Scene.state` and `SceneVersion.state`.
   The test suite had masked it (unflushed inserts in the transactional
   tests); the scene test now flushes before its JDBC count query.
2. **MCP stdio log pollution:** the MCP server logged to stdout, corrupting
   the JSON-RPC stream, so the client timed out. Fixed with
   `logback-spring.xml` sending all server logging to stderr.
3. **MCP client timeout:** server boot takes ~11 s; client timeout raised
   15 s → 30 s.
4. **Build VM quirk:** the system JDK's truststore symlink is broken after
   VM resets (`/etc/ssl/certs/java/cacerts` missing), so Maven must run
   with `JAVA_HOME=/home/hatch/.local/jdk21` (Temurin). Documented in
   AGENTS.md.

## Scene domain service, object APIs, spatial validation, asset catalog (verified 2026-11-30)

Branch: `feature/scene-domain-service` (worktree `../scenemind-ai-domain`, base 63139fe). No push has been made.

- **SceneDomainService** (`com.scenemind.scenes`): the single authority for
  scene mutation — create/retrieve scene, add/update/remove object,
  createRoom, updateMaterial, updateLighting, full-document save. Every
  mutation takes `expectedRevision`, runs in one transaction (apply to
  JSONB, bump revision server-side, write a `scene_versions` row); stale
  revision → structured 409 `{code: "STALE_REVISION", message,
  currentRevision}`. `SceneService` is now a thin facade over it; no
  duplicated logic. Object defaults: omitted rotation/scale/visible/
  material filled in; asset objects get dimensions from the catalog.
- **Object REST APIs** (all owner-scoped, JWT as Day 1), each as
  `/api/v1/scenes/{id}/...` plus the project-scoped mirror
  `/api/v1/projects/{projectId}/scenes/{sceneId}/...`: `GET /api/v1/scenes/{id}`
  (full document + revision), `POST .../objects` → 201, `PATCH
  .../objects/{objectId}` (partial merge, unspecified preserved),
  `DELETE .../objects/{objectId}` (body or `?expectedRevision=`),
  `POST .../validate`, and `POST .../room` (extra, needed by the frontend
  room UI — documented as an addition). 400 on non-finite numbers,
  non-positive dimensions/scales, unknown assetId, malformed UUIDs.
  Day 1 `PUT` full-document save verified still working after object ops.
- **Room construction**: Floor plane at y=0 + Wall North/South/East/West
  boxes on the floor edges (North/South span width + 2×thickness, East/West
  span depth), no ceiling by default (optional flag adds a Ceiling plane);
  second call replaces the room in one revision bump. Convention
  documented in `docs/scene-schema.md`.
- **Spatial validation** (`com.scenemind.spatial`): world-space AABBs
  (Euler XYZ, R = Rx·Ry·Rz, pivot = geometric center); collision vs
  contact via `scenemind.spatial.contact-tolerance` (default 0.02 m);
  floor contact valid, resting-on-another-object valid, overhang =
  PARTIAL_SUPPORT warning, floating = UNSUPPORTED_PLACEMENT error;
  furniture–wall intersection = out-of-bounds; architectural geometry
  never collides with furniture. Deterministic 0.25 m grid
  candidate-position search (north→south, west→east, first fit) returns a
  position or null. `POST .../validate` → `{status: VALID|WARNING|INVALID,
  issues[], suggestions[]}`.
- **Asset catalog**: Flyway V2 seeds `asset_catalog` with the 15
  procedural assets (dimensions width×height×depth, license
  `Procedural (SceneMind, CC0)` on each); `GET /api/v1/assets`
  (`?category=` filter) and `GET /api/v1/assets/{id}` serve it. Day 1
  project-scoped asset rows are untouched.
- **SceneValidator tightened**: non-finite numbers rejected everywhere;
  scale components must now be positive (was: non-zero).
- **Live verification** (backend on :8081, demo user, scratch project
  deleted afterwards): room → 5 objects rev 1; two sofas at the same spot
  → validate INVALID/COLLISION with suggestion `[-3.75, 0.425, -4.3]`;
  PATCH to the suggestion → VALID; stale rev → 409 with
  `currentRevision: 3`; 5 `scene_versions` rows for the 5 mutations;
  `GET /api/v1/assets` returns all 15. (Port 8080 was already held by the
  main workdir's Day 1 backend, which was left running; the :8081 instance
  was stopped afterwards. The main-workdir backend was briefly stopped by
  an over-broad `pkill` during cleanup and immediately restarted — health
  UP on :8080 again.)

## Tests — 58/58 passing

`cd backend && ./mvnw test` — **Tests run: 58, Failures: 0, Errors: 0,
Skipped: 0. BUILD SUCCESS.** (The 44 pre-existing tests all still pass;
15 new MCP tests were added. No separate MCP jar build is needed anymore.)

| Test class | Tests | Covers |
|---|---|---|
| `McpClientListsToolsTest` | 2 | Real MCP client lists exactly the 8 tools over Streamable HTTP; REST `/api/v1/mcp/tools` returns the same 8 from the live registry; unauthenticated MCP + REST access rejected |
| `McpServerToolsTest` | 12 | All 8 tools over the real protocol: happy paths, stale-revision errors, invalid-argument errors, update preserves unspecified properties, collision detection, cross-owner 404 |
| `McpVerificationClientTest` | 1 | 10-step verification sequence: connect → discover → context → room → search sofa → add → update → validate → save → REST GET confirms room + sofa + revision 4 |
| `SceneDomainServiceTest` | 7 | add/update/remove object, stale 409 + currentRevision, invalid input 400s, room build + replace, material/lighting |
| `SpatialValidationServiceTest` | 14 | sofa–sofa collision, floor contact, lamp-on-table, out-of-bounds, wall hit, invalid scale, unknown asset, non-finite coords, floating, partial support, architectural exclusion, candidate free spot / null in full room / null without floor |
| `SceneObjectApiTest` | 8 | full object lifecycle over HTTP, structured 409, invalid 400s, room + validate, collision over HTTP, project-scoped mirror, catalog (15 items, sofa dims, category filter), cross-owner 404 + Day 1 PUT compat |
| Day 1 classes (unchanged) | 14 | Auth/projects, scenes, Flyway, health, Ollama fail-soft |

## Bugs found and fixed during verification

1. **Plane half-extents:** the validation service first treated a plane as
   an XZ slab (`[w/2, 0, h/2]`), which made the rotated floor's AABB
   degenerate (y ∈ [-5, 5], z ≈ 0) — everything looked out-of-bounds and
   the candidate search returned null. Fixed: a plane's local frame is XY
   with zero thickness in Z (`[w/2, h/2, 0]`), like three.js
   PlaneGeometry; the -π/2 X rotation lays it flat.

## Known issues / not yet verified

- **Ollama BLOCKED in this VM:** no `ollama` binary; `curl` to
  `localhost:11434` fails (connection refused, exit 7 — nothing listening).
  No model downloaded, none attempted. Client is implemented
  (`OllamaChatModel`, base URL from `OLLAMA_BASE_URL`, model
  `qwen2.5:7b` — **provisional** until a tool-call round-trip is verified
  on Sai's Mac). Health reports `ollama: DOWN` with the reason; chat
  returns 503. To verify on the Mac: `ollama serve`, `ollama pull
  qwen2.5:7b`, then health should show `ollama: UP` and chat should reply.
- **Docker Compose NOT run here:** Docker is blocked in the build VM
  (`setns: operation not permitted`). Compose file validated by YAML
  parsing only. Live run happens on Sai's Mac (Ollama on the host, not in
  Compose).
- Agent runs / tool calls: tables exist; no endpoints yet (next phase).
  Assets: no file upload yet. WebSocket: no business events yet.

## Commits (branch `feature/backend-foundation`)

- `backend-foundation: Spring Boot scaffold, security baseline, health endpoints`
- `scenes: project and scene CRUD with JSONB state and revision guard`
- `mcp: MCP server with scene.validate tool and client tool listing`
- (plus fix commits below)

---

## Frontend — asset library, rooms, persistence (branch `feature/asset-library`, 2026-11-30)

Worktree `scenemind-ai-assets`, base `63139fe`. No backend touched; no push.

### What works (verified 2026-11-30)

- **Asset library:** 15 catalog assets with real rendered thumbnails
  (offscreen WebGL, fixed 3/4 angle, cached data URLs), search
  (name/description/tags) and 8 category chips. Verified live in a real
  headless Chromium against the dev server (:4201): 15 cards, 15 data-URL
  thumbnails, search "chair" → 3, category Bedroom → Bed only.
  Screenshot `screenshots/11-asset-library.png`.
- **Asset builders:** one grouped-primitive builder per asset
  (`core/assets/asset-builders.ts`); every builder returns a Group with
  >1 mesh and exact catalog bounding-box dimensions, centered on the
  pivot. Verified by unit tests and by rendering sofa / coffee table /
  television in the viewport from scene objects
  (`screenshots/12-furnished-room.png`).
- **Rendering:** `RenderingService` renders asset Groups (recursive
  picking, per-mesh selection highlight, gizmo attach, BoxHelper),
  primitive meshes unchanged. Click-select on a sofa, Move-gizmo drag,
  and the properties panel (type `asset`, fixed-colors note) verified
  live (`screenshots/14-sofa-selected.png`, `15-sofa-moved.png`).
- **Drag-end persistence:** a gizmo drag persists once via PATCH on
  mouse-up (never per mousemove). Live: drag moved sofa X 0 → 1.537;
  the PATCH failed with 500 (endpoint not live — see below) and the UI
  showed "Could not save the move. The server returned an error (500)."
  with the move kept locally as "Unsaved changes".
- **Refresh persistence:** reload re-GETs the scene; the 3-asset scene
  survived refresh with revision intact
  (`screenshots/16-after-refresh.png`).
- **Room builder UI:** 6 × 5 × 2.7 m defaults, 0.15 m walls,
  wood/plaster materials, confirm-to-replace, Hide walls toggle.
  Room membership is remembered from the create response + localStorage;
  a lone "Floor" plane (seeded demo scene) is NOT treated as a room
  (bug found live, fixed, covered by tests).
- **Validation tab:** server validation via POST .../validate with
  status badge, issues + suggested corrections, and apply-suggested-
  placement; loading/failure states shown. Live: failure path shows
  "Server validation failed — the server returned an error."
- **Error handling:** every Day 2 call that fails shows a toast/error
  text — nothing fails silently. The backend status dot no longer flips
  to "unreachable" on a 5xx (a 5xx is a live backend answering); only a
  network failure (status 0) does that.
- **Full-document Save** unchanged (PUT, Day 1 route).

### Tests — 57/57 passing

`cd frontend && npm test -- --watch=false` — **Tests: 58 passed, 0 failed
(9 files).** New: asset catalog (9), asset builders (8), scene-state
room/revision (5 new), scene-sync 409/retry (5). Build passes
(`npm run build`).

### NOT yet verified live — backend endpoints not live

The parallel backend worker's endpoints were NOT live at verification
time (2026-11-30 ~06:32 EST): `GET /api/v1/assets` → 500 "No static
resource api/v1/assets" on the running backend (restarted 06:31, still
the Day 1 code). The frontend was built strictly against the contract
and every call path was exercised against the live backend to prove the
failure is visible, not silent. Still to verify once the endpoints land:
create a 6×5 room via the UI, add sofa + coffee table + TV via the
library, move the sofa (PATCH success + revision bump), Save, refresh,
toggle Hide walls, run server validation. The UI flows for all of these
are wired and waiting on the endpoints.

### Verification artifacts (temporary, in the dev DB — safe to delete)

- Project `zz-asset-verify` (`ea70c32e-e546-4a04-9c7f-82b20b47006e`),
  scene "Asset Render Check" (`d46c1bea-8d4b-4fd9-8981-98deeb3e25c6`),
  revision 1, 3 asset objects (sofa, coffee table, television) seeded
  via the working Day 1 PUT to prove the asset render path. The demo
  scene (Studio Scene) was NOT modified — still revision 0, 7 objects.
- Dev server for this worktree was left running on :4201 (the Day 1
  :4200 server belongs to the main worktree and was not touched).

### Commits (branch `feature/asset-library`)

- `90a4a16` assets: procedural catalog of 15 assets with grouped-primitive builders and thumbnails
- `55b5aab` editor: asset library UI, room builder, drag-end persistence, server validation

### Verification fixes (branch `feature/day2-verification-fixes`, 2026-11-30)

Three defects from Day 2 final verification on merged main (`513a6e5`), all
fixed frontend-only and verified in a real browser (headless Chromium, demo
login, throwaway scene — Studio Scene untouched at rev 0, 7 objects):

- Room builder shipped colour-name defaults (`wood`/`plaster`) the backend
  validator rejects with 400. Defaults are now `#9c7b54` / `#ddd6c9`, inputs
  labelled as hex colours with a `#rrggbb` placeholder, and non-hex input is
  rejected client-side with a clear message. Verified: room created with
  shipped defaults, rev 0 → 1, Floor + 4 walls render.
- Asset thumbnails were all broken: `thumbnailFor()` returned the server's
  `procedural:<id>` token before consulting locally rendered data URLs, and
  the renderer skipped any asset with a server thumbnail set. It now prefers
  the local data URL and uses the server value only for real http(s)/data:
  URLs. Verified: 15/15 thumbnails load (`naturalWidth > 0`), 0 console errors.
- "Move to suggested position" never rendered: `suggestionFor()` matched on
  a singular `issue.objectId` that is always undefined, while the backend
  reports `objectIds[]`. It now matches any suggestion whose objectId is in
  `issue.objectIds` (singular kept as legacy fallback); `objectIds` added to
  the validation issue type. Verified: deliberate sofa/coffee-table overlap
  (both at `[-1.4, 0.425, 0]`) → INVALID with 2 fix buttons → click → VALID.
- Build passes; `npm test -- --watch=false`: 67 passed (10 files), incl. 9
  new regression tests in `verification-fixes.spec.ts`.
- Known issue (not fixed): gizmo drags perturb Y slightly (e.g. sofa
  0.425 → 0.672 on an X drag) — the drag does not stay purely on the
  grabbed axis.

### Spawn-placement fix (branch `feature/asset-spawn-placement`, 2026-11-30)

- New assets spawned overlapping existing furniture (centre + stagger), so the
  scene was INVALID before the user did anything. Adding an asset now scans a
  0.25 m grid inside the room bounds (10x10 m around the origin with no room)
  and picks the first position whose AABB does not intersect any furniture
  AABB or wall, using the backend validator's convention (pivot = geometric
  centre, 0.02 m contact tolerance). Floor/Ceiling/Window/Door are excluded
  from the collision check; walls stay obstacles (backend rejects wall
  intersection as OUT_OF_BOUNDS). No free position falls back to the old
  default with the toast "No free spot found — placed at the default
  position, check validation". 409 reload-and-retry-once kept, re-scanning
  after the reload. Pure client-side scan, no backend change.
- Build passes; `npm test -- --watch=false`: 79 passed (11 files), incl. 12
  new tests (sequential Sofa/Coffee Table/Television spawns collide with
  nothing; full-room and too-big-asset return the fallback; architectural
  objects ignored).
- Real-browser verification still pending (no browser access in this
  session): drive http://localhost:4200 as demo, create a 6x5 room with
  shipped defaults, add Sofa then Coffee Table then Television, confirm
  VALID in the Validation tab with no user moves.

# API contracts — SceneMind AI

Endpoint contracts added or changed by the checkpoints / active-run guard
work. The full endpoint inventory lives in `README.md` and
`docs/agent-runs.md` (agent runs) / `docs/mcp-tools.md` (MCP tools). Errors
use the `ApiError` envelope unless a structured body is noted; scene routes
are owner-scoped through the scene's project — a scene belonging to another
user reads as **404**, never 403-with-a-leak.

## Scene versions (checkpoints)

Every save, object mutation, room build, material/lighting change and
agent-run checkpoint writes a `scene_versions` row. The list below is the
scene's full append-only history, newest first. `scene_versions` has no
description column by design: the `save_scene` description is validated,
returned and logged, but not persisted.

### `GET /api/v1/scenes/{sceneId}/versions`

List checkpoints (metadata only — never the full state).

```json
[
  {"id": "…", "sceneId": "…", "revision": 3, "objectCount": 7,
   "createdAt": "2026-11-30T09:00:00Z"},
  {"id": "…", "sceneId": "…", "revision": 2, "objectCount": 6,
   "createdAt": "2026-11-30T08:59:00Z"}
]
```

- Owner-scoped: cross-owner → **404**. Unauthenticated → **403**.
- Unknown scene → **404**.

### `POST /api/v1/scenes/{sceneId}/versions/{versionId}/restore`

Restores that version's state as the current scene — as a **new revision**,
never by rewriting history. The restored document is persisted with a
server-side revision bump and a fresh `scene_versions` row, so every
version that existed before the restore is still there afterwards. Returns
the restored scene (`SceneResponse`, same shape as `GET /api/v1/scenes/{id}`).

Body (or `?expectedRevision=` query param):

```json
{"expectedRevision": 3}
```

- `expectedRevision` is required and must equal the current revision:
  stale → **409** `{code: "STALE_REVISION", message, currentRevision}`.
  The revision guard applies because a restore is a mutation like any
  other — restoring on a stale revision could clobber newer edits.
- Active agent run on the scene → **409** `ACTIVE_AGENT_RUN` (below).
- Unknown version, or a version from another scene → **404**.
  Cross-owner scene → **404**.
- On success the backend broadcasts a `VERSION_RESTORED` realtime event
  (`{restoredFromVersionId, restoredFromRevision, newRevision}` in the
  payload, `revision` = the new revision). Broadcasting is best-effort: a
  publish failure never rolls the restore back.

## Active-run guard

While an agent run is **active** (`QUEUED`, `RUNNING` or `VALIDATING`) on a
scene, human REST mutations on that scene are rejected:

```
HTTP/1.1 409 Conflict
{"timestamp": "…", "status": 409, "error": "Conflict",
 "code": "ACTIVE_AGENT_RUN",
 "message": "Scene <sceneId> is being edited by active agent run <runId>; human edits are blocked until the run finishes or is cancelled",
 "sceneId": "…", "runId": "…", "path": "…"}
```

Guarded (human) mutations — object add/patch/delete, room build,
material update, lighting update, full-document save (`PUT`), checkpoint
and version restore. Read-only routes (`GET` scene, `GET` versions,
`POST .../validate`) are **not** blocked: the editor can keep reading the
scene and its validation state while a run is in flight.

The agent's **own** tool calls are never blocked by the guard. The
distinction is an execution context, not caller identity: every MCP tool
call runs inside `AgentExecutionContext.runAsAgent` (set in the single
`SceneMcpTools.guard` funnel, on the tool-execution thread, cleared in a
`finally`), as do the orchestrator's pre/post-run checkpoints. A human
REST call never sets the flag, so it always takes the guarded path. If the
flag ever failed to propagate, the failure mode is fail-closed — the agent
call is rejected with 409 instead of silently racing a human edit. The
same `ACTIVE_AGENT_RUN` code (status 409, with `runId`) is what an MCP
client would see if a second run's tools hit a scene while another run is
active; concurrent runs on one scene are otherwise serialized only by the
revision guard (see "Known issues" in `docs/agent-runs.md`).

The editor should surface the 409 with the run id (poll
`GET /api/v1/agent-runs/{runId}` or offer cancel) rather than retrying
the mutation: retrying while the run is active just 409s again, and once
the run finishes the revision has usually moved, so the mutation must be
re-read and retried with the current revision anyway.

## Scene templates

Three built-in starting scenes, built only from the procedural asset
catalog plus a room shell (Floor + four walls), seeded at revision 0
into a "Templates" project for the demo user (`TemplateSeeder`,
idempotent, skipped under the `test` profile, runs after `DemoSeeder`).
Every template document is validated against the JSON schema AND the
spatial validator before it is written — a template that fails either
check fails startup instead of shipping an invalid scene. Template
scenes are ordinary scenes: they open in the editor and edit/persist
with normal revisions.

### `GET /api/v1/templates`

Read-only list of the templates, in definition order. Authenticated
but not owner-scoped (shared read-only data, like the asset catalog);
returns `[]` when nothing is seeded (demo seeding disabled).

```json
[
  {"id": "modern-living-room", "name": "Modern Living Room",
   "description": "A 6×5 m living room with a sofa, coffee table, TV, two plants and warm lighting.",
   "sceneId": "…", "projectId": "…"},
  {"id": "professional-office", "name": "Professional Office",
   "description": "An 8×6 m office with four desks, four chairs and a bookshelf.",
   "sceneId": "…", "projectId": "…"},
  {"id": "minimalist-bedroom", "name": "Minimalist Bedroom",
   "description": "A 5×4 m bedroom with a double bed, cabinet, floor lamp and plant.",
   "sceneId": "…", "projectId": "…"}
]
```

- `id` is the stable template slug; `sceneId` is the scene to open
  (`GET /api/v1/scenes/{sceneId}`) and edit like any other scene.
- The three templates (all spatial status `VALID`):
  - **Modern Living Room** — 6×5×2.7 m room; TV against the north wall,
    coffee table between it and the sofa, a plant in each far corner,
    warm lighting (ambient `#ffd9a0` at 0.9, directional `#fff2dd`).
    10 objects (5 room + 5 furniture).
  - **Professional Office** — 8×6×2.7 m room; four desks in a row with
    one chair behind each, bookshelf against the south wall.
    14 objects (5 room + 9 furniture).
  - **Minimalist Bedroom** — 5×4×2.7 m room; double bed, cabinet
    against the east wall, floor lamp and plant in the south corners.
    9 objects (5 room + 4 furniture).
- Caveat: opening/editing a template scene goes through the normal
  owner-scoped scene endpoints, so it works as the demo user; another
  user opening a template `sceneId` reads **404**. A future "copy
  template into my project" step is not part of this contract.

## Validated scene import

### `POST /api/v1/scenes/{sceneId}/import` (mirror: `POST /api/v1/projects/{projectId}/scenes/{sceneId}/import`)

Replaces the scene's content with an imported scene document, after
validating it twice. **This is the exact, final contract the import UI
is built against.**

Request: `POST /api/v1/scenes/{sceneId}/import?expectedRevision={currentRevision}`

- **Body** — the complete scene document, exactly the schema an export
  produces (`GET /api/v1/scenes/{id}` → `state`): `sceneId`,
  `schemaVersion: 1`, `revision`, `name`, `units: "meters"`, `objects`,
  `lighting`, `environment`. All required fields must be present.
- **`expectedRevision` is a query parameter, required.** It is NOT in
  the body: the body IS the scene document and the schema forbids extra
  fields (`additionalProperties: false`), so there is nowhere in the
  body for it to go. Missing → **400** `"expectedRevision is required
  (?expectedRevision=)"`. Stale → **409** `{code: "STALE_REVISION",
  message, currentRevision}`.
- **The document's own `sceneId`, `name` and `revision` are ignored**
  and forced to the target scene (its id, its name, current revision
  + 1), so an export of scene A imports cleanly into scene B. They must
  still be present and schema-valid (a `sceneId` that is not a UUID, or
  a missing `revision`, fails schema validation).

Validation order (first failure wins, nothing is written):

1. **JSON schema** (`SceneValidator`, same rules as the PUT save):
   failure → **400** `"Scene import failed schema validation: <violations>"`.
2. **Spatial validation** (`SpatialValidationService`, same rules as
   `POST .../validate`): status `INVALID` → **400** `"Scene import
   failed spatial validation: <TYPE: message; …>"` (e.g. `COLLISION:
   Objects 'Sofa' and 'Sofa Two' intersect by 0.850 m.`,
   `INVALID_ASSET_REFERENCE: Object 'Ghost' references unknown asset
   'no-such-asset'.`). Status `WARNING` (only partial-support warnings,
   no errors) is **accepted**; only `INVALID` is rejected.

Success → **200** with the updated scene (`SceneResponse`, same shape
as `GET /api/v1/scenes/{id}`): revision bumped by 1, a new
`scene_versions` row written, `SCENE_UPDATED` + `SCENE_SAVED`
broadcast. Example:

```json
{"id": "…", "projectId": "…", "name": "Main Scene", "revision": 2,
 "state": {"sceneId": "…", "schemaVersion": 1, "revision": 2, "name": "Main Scene",
           "units": "meters", "objects": […], "lighting": {…}, "environment": {…}},
 "createdAt": "…", "updatedAt": "…"}
```

Other statuses: unknown scene → **404**; cross-owner → **404**; active
agent run on the scene → **409** `ACTIVE_AGENT_RUN` (same guard as
every other human mutation); malformed JSON body → **400**
`"Malformed JSON request body"`; unauthenticated → **403**.

**Editor UI (wired, verified live 2026-11-30):** the editor's Export
menu offers Scene JSON (.json, the document above), Import scene
(.json — file picker → this endpoint, never a client-side-only
validation + PUT, so an invalid file is rejected by the server and the
current scene is untouched), Screenshot (.png, the viewport as an
image), and 3D model (.glb, glTF binary via three.js `GLTFExporter`).
Verified: PNG download 76,999 bytes; GLB download 171,900 bytes with
`glTF` magic; valid import 200 (rev +1); schema-invalid file 400 with
the revision unchanged.

Example — round-trip an export:

```bash
# export (state is the document)
curl -H "Authorization: Bearer $TOKEN" http://localhost:8080/api/v1/scenes/$ID \
  | jq .state > scene.json
# import it back (revision is now 1, so expectedRevision=1)
curl -X POST -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  --data @scene.json \
  "http://localhost:8080/api/v1/scenes/$ID/import?expectedRevision=1"
```

## Undo / Redo (decision + wired UI)

Undo/Redo is implemented **entirely through the restore endpoint** — no
extra backend work is needed, and no new endpoint was added for it:

- **Undo** = restore the previous version (`GET .../versions`, pick the
  row below the current revision). **Redo** = restore the version that was
  undone from. The frontend tracks the undone-from version id in a
  client-side stack (`SceneSyncService` history: past/future version-id
  stacks, seeded from `GET .../versions` when a scene loads); the backend
  retains every version, so redo is just another restore.
- Undo creates a **new revision** (history is append-only): after an undo
  the current revision is higher than before, and the undone state is
  itself a restorable version. Undo/redo must therefore address versions
  by **id**, never by revision number.
- Undo/redo is blocked during an active agent run (409
  `ACTIVE_AGENT_RUN`, same as any human mutation) and requires the current
  `expectedRevision` (409 `STALE_REVISION` otherwise). The editor buttons
  (↶ Undo / ↷ Redo, plus Ctrl+Z / Ctrl+Shift+Z) are enabled only when
  their stack is non-empty and no run is active; a new edit clears the
  redo stack. A reload triggered by an outside change re-seeds the stacks
  and orphans any redo stack.
- **Verified live (2026-11-30, final verification):** delete an object
  (10 → 9 objects, rev 10) → Undo (→ 10 objects, rev 11) → Redo (→ 9
  objects, rev 12), with the "Redid the change." toast; buttons enabled
  exactly when their stack is non-empty. Unit coverage:
  `scene-history.spec.ts` (12 tests).

## Authorization audit (verified)

- Auth: `POST /api/v1/auth/register` / `/login` are public (BCrypt
  passwords, JWT 8h TTL); `GET /api/v1/auth/me` returns the caller.
  Duplicate register → 409, wrong password → 401, unauthenticated
  protected route → 403.
- Every protected route requires a JWT (`SecurityConfig`: only
  `/api/v1/auth/**`, `/api/v1/health`, `/actuator/health|info`,
  `/ws/**` handshake and `OPTIONS` are permit-all).
- Ownership is enforced in services, not just the frontend: projects,
  scenes, objects, versions, assets (project-scoped rows), agent runs and
  agent tool calls are all owner-scoped through the project; cross-owner
  access reads as 404. The global asset catalog (`GET /api/v1/assets`)
  and the MCP tool listing (`GET /api/v1/mcp/tools`) are authenticated
  but intentionally not project-scoped (read-only shared data).
- MCP execution stays bound to the authenticated context: tools take no
  `userId` parameter (verified: no tool's input schema contains
  `userId`); the owner is captured from the request's JWT into the MCP
  transport context by `McpServerConfig`, with the Spring Security
  context as fallback. `/mcp` itself requires the same JWT as the REST
  API and is served only by this backend — there is no separate public
  MCP endpoint.
- STOMP `/ws`: the HTTP handshake is permit-all, but `CONNECT` requires
  `Authorization: Bearer <jwt>` and is rejected without a valid token
  for a known user (`WebSocketConfig`).
- Gaps found and closed by tests in this change: project-scoped asset
  list/create cross-owner (404) and the versions list/restore cross-owner
  (404) previously had no dedicated test; the MCP `userId`-absence check
  is now asserted against the live tool registry.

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

## Undo / Redo (decision)

Undo/Redo is implemented **entirely through the restore endpoint** — no
extra backend work is needed, and no new endpoint was added for it:

- **Undo** = restore the previous version (`GET .../versions`, pick the
  row below the current revision). **Redo** = restore the version that was
  undone from. The frontend tracks the undone-from version id in a
  client-side stack; the backend retains every version, so redo is just
  another restore.
- Undo creates a **new revision** (history is append-only): after an undo
  the current revision is higher than before, and the undone state is
  itself a restorable version. Undo/redo must therefore address versions
  by **id**, never by revision number.
- Undo/redo is blocked during an active agent run (409
  `ACTIVE_AGENT_RUN`, same as any human mutation) and requires the current
  `expectedRevision` (409 `STALE_REVISION` otherwise).
- The UI work (buttons, stack, disabled states) belongs to the frontend;
  until it is wired, Undo/Redo stays visibly DISABLED.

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

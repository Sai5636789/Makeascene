# WebSocket real-time events

Live scene, agent-run and validation events over STOMP (`/ws`, JWT on
CONNECT) with Redis Pub/Sub fan-out. PostgreSQL stays the source of
truth: events are notifications about committed changes, never a durable
store. A client that reconnects (or misses events) reloads the
authoritative scene via `GET /api/v1/scenes/{sceneId}`.

## Connection

- Endpoint: `ws://<host>:8080/ws` (plain WebSocket; SockJS also served on
  the same path).
- CONNECT must carry a `Authorization: Bearer <jwt>` STOMP header
  (whitespace trimmed, same JWT as the REST API). Unauthenticated CONNECT
  is rejected. No `/app` destinations are used — the server only pushes.

## Topics

| Topic | Events |
|---|---|
| `/topic/projects/{projectId}/scene-events` | `OBJECT_ADDED`, `OBJECT_UPDATED`, `OBJECT_REMOVED`, `SCENE_UPDATED`, `SCENE_SAVED`, `VERSION_RESTORED` |
| `/topic/projects/{projectId}/agent-events` | `AGENT_STARTED`, `AGENT_COMPLETED`, `AGENT_FAILED`, `AGENT_CANCELLED`, `TOOL_STARTED`, `TOOL_COMPLETED`, `TOOL_FAILED` |
| `/topic/projects/{projectId}/validation-events` | `VALIDATION_COMPLETED` |
| `/user/queue/errors` | Error messages (e.g. a rejected subscription). Subscribe to this first. |

## Envelope

Every event — on every topic and on the Redis channel — uses exactly
this envelope:

```json
{
  "eventId": "3f2c…",
  "eventType": "OBJECT_ADDED",
  "projectId": "…",
  "sceneId": "…",
  "runId": null,
  "objectId": "…",
  "revision": 3,
  "timestamp": "2026-11-30T09:19:45.123Z",
  "payload": { "...": "type-specific, always a JSON object" }
}
```

- `eventId` — UUID, unique per event; used for dedup (below).
- `eventType` — one of the 14 types in `SceneEventType`.
- `projectId` / `sceneId` — the project and scene the event belongs to.
- `runId` — the agent run, set only on agent/tool events.
- `objectId` — the affected object, set only on object events.
- `revision` — the scene revision **after** the mutation the event
  describes. For agent events it is the scene's current revision when it
  can be resolved, otherwise 0.
- `timestamp` — ISO-8601 UTC instant the event was created.
- `payload` — always a JSON object; shape per type below.

## Event types and payloads

### Scene events (`scene-events` topic)

| Type | Emitted when | Payload |
|---|---|---|
| `OBJECT_ADDED` | An object is added (`POST …/objects`, MCP `add_object`) | The added object node (id, name, type, position, …) |
| `OBJECT_UPDATED` | An object is patched or its material changed (`PATCH …/objects/{id}`, MCP `update_object`, material update) | The full updated object node |
| `OBJECT_REMOVED` | An object is removed (`DELETE …/objects/{id}`, MCP `remove_object`) | `{objectId, name}` of the removed object |
| `SCENE_UPDATED` | The full document is saved (`PUT …/scenes/{id}`), lighting is changed, or a room is built (`POST …/room`, MCP `create_room`) | `{revision}` plus, for lighting, the merged `lighting` block; for a room, `objectIds` + `names` |
| `SCENE_SAVED` | The full document is saved (`PUT …/scenes/{id}`) or a checkpoint is written (`SceneDomainService.checkpoint`, MCP `save_scene`) | `{revision}` plus `checkpointId` and `description` for checkpoints |
| `VERSION_RESTORED` | A checkpoint is restored via `POST .../versions/{versionId}/restore` | `{restoredFromVersionId, restoredFromRevision, newRevision}` in the payload, `revision` = the new revision |

A full-document save emits both `SCENE_UPDATED` (the document changed)
and `SCENE_SAVED` (the new revision was persisted); a checkpoint emits
only `SCENE_SAVED`. Scene creation and deletion emit no event (there is
no `SCENE_CREATED` type).

### Agent events (`agent-events` topic)

| Type | Emitted when | Payload |
|---|---|---|
| `AGENT_STARTED` | A run transitions QUEUED → RUNNING | `{status: "RUNNING", prompt}` |
| `AGENT_COMPLETED` | A run finishes COMPLETED — or PARTIALLY_COMPLETED (payload `status` carries the true status) | `{status, summary, durationMs, toolCallCount}` |
| `AGENT_FAILED` | A run finishes FAILED (e.g. Ollama unavailable, timeout) | `{status, error, durationMs, toolCallCount}` |
| `AGENT_CANCELLED` | A run is cancelled (request-thread cancel, or the async loop observing the flag) | `{status: "CANCELLED", durationMs, toolCallCount}` |
| `TOOL_STARTED` | A tool-call attempt begins (model call, validation round, or the automatic `get_scene_context` re-read after `STALE_REVISION`) | `{toolName, arguments, durationMs: 0}` |
| `TOOL_COMPLETED` | A tool-call attempt succeeds — the persisted outcome | `{toolName, arguments, result, durationMs}` |
| `TOOL_FAILED` | A tool-call attempt fails — unknown tool, invalid arguments, a repeated identical failed call, or a real tool error — the persisted outcome | `{toolName, arguments, error, durationMs}` (plus `result` when one exists) |

No simulated progress is emitted: `TOOL_*` events bracket real,
persisted `agent_tool_calls` rows, and `AGENT_*` events follow the real
run-row transitions. A run that fails before any tool call (Ollama down)
emits exactly `AGENT_STARTED` then `AGENT_FAILED`, with 0 tool calls.

### Validation events (`validation-events` topic)

| Type | Emitted when | Payload |
|---|---|---|
| `VALIDATION_COMPLETED` | `POST …/validate` returns (REST validate; the agent's own `validate_layout` calls surface as `TOOL_*` events instead) | The validation result `{status: VALID\|WARNING\|INVALID, issues[], suggestions[]}` |

## Authorization

- CONNECT: JWT required (see above).
- SUBSCRIBE to `/topic/projects/{id}/…` is allowed **only** when the
  authenticated user owns project `{id}`. Otherwise the subscription is
  dropped — it is never registered with the broker, so no events are
  delivered — and an error is sent to the subscriber's
  `/user/queue/errors`:
  ```json
  {"code": "FORBIDDEN", "message": "Project not found or not owned by the authenticated user: …", "destination": "/topic/projects/…/scene-events"}
  ```
- Subscriptions to any other `/topic/…` destination are rejected the
  same way. Subscriptions to `/user/queue/errors` are always allowed.
- REST authorization is unchanged: a non-owner REST call still 404s.

## Delivery guarantees

- **After-commit only.** `SceneEventPublisher.publish` defers delivery
  with `TransactionSynchronizationManager` until `afterCommit` when
  called inside a transaction, so a mutation that rolls back (stale
  revision → 409, invalid input → 400) never emits. Called outside a
  transaction (the async agent-run thread), it delivers immediately.
- **At-least-once, deduped.** Delivery is: publisher → Redis channel
  `scenemind:events:{projectId}` → listener → STOMP topic. The listener
  dedupes by `eventId` with an atomic Redis `SET NX` seen-key
  (`scenemind:events:seen:{instanceId}:{eventId}`, 10-minute expiry)
  and forwards each event once to its own broker. The dedup is
  deliberately **per instance, not global**: a global seen-set would
  let the first instance to see an event suppress delivery on every
  other instance, breaking multi-instance fan-out. A duplicate publish
  (e.g. a retry) is still delivered only once per instance.
- **Redis is never durable.** No state is read back from Redis; a Redis
  outage is logged and the (already committed) mutation is not failed —
  live clients simply miss that notification and reload via REST.
  Ordering across topics is not guaranteed; within one topic, events for
  one scene arrive in commit order in the single-instance case.
- **Multi-instance fan-out is NOT verified.** The channel scheme
  (`scenemind:events:{projectId}`, one channel per project) is designed
  so every instance's listener forwards to its own connected clients,
  but Docker Compose cannot run in this VM, so fan-out across instances
  has not been exercised. Single-instance publish → Redis → STOMP is
  verified by `SceneEventTest`.

## Client guidance (frontend)

1. Connect with the JWT, subscribe to `/user/queue/errors` first, then
   the project's three topics.
2. On `OBJECT_*` / `SCENE_UPDATED`, apply the payload to local state;
   on `SCENE_SAVED` / `VERSION_RESTORED`, adopt the new `revision`.
3. On `AGENT_*` / `TOOL_*`, update the agent panel from the payload —
   never invent progress between events.
4. On reconnect, or on any revision mismatch (a later event arrives
   with a `revision` that skips one), reload the scene via REST; the
   database, not the event stream, is authoritative.

## Verified (final verification, 2026-11-30)

- Two-tab live sync against the real stack: an object added in one tab
  appeared in the second tab's hierarchy with no refresh (Plant A,
  revision 5), and the status bar showed `Live: connected`.
- Agent-run events over the socket: `AGENT_STARTED` then `AGENT_FAILED`
  (Ollama down), observed in order by the raw STOMP probe on Day 4 and
  reflected in the agent panel on Day 5 (FAILED badge + verbatim error).
- Unauthorized SUBSCRIBE to another user's project topics is dropped
  and answered with `FORBIDDEN` on `/user/queue/errors`; no events leak.
- Multi-instance fan-out remains unverified (see "Delivery guarantees").

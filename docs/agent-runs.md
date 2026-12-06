# Agent runs — SceneMind AI

Async, MCP-driven scene editing: a user prompt becomes an agent run that
drives the Ollama model, which proposes tool calls that the orchestrator
validates and executes **only** through the genuine MCP client against
the backend's own `/mcp` endpoint. The agent never calls
`SceneDomainService` / `SceneMcpTools` directly, so the revision guard,
ownership checks and spatial validation apply to agent edits exactly as
they do to human edits.

## Endpoints

All routes are owner-scoped through the scene's project exactly like the
scene APIs: a run whose scene belongs to another user reads as **404**.
Errors use the `ApiError` envelope.

| Method | Route | Meaning |
|---|---|---|
| `POST` | `/api/v1/scenes/{sceneId}/agent-runs` | Create a run (`{"prompt": "..."}`) → **202** with the run in `QUEUED`; the async run starts immediately. **409** `ACTIVE_AGENT_RUN` (with the active `runId`) while another run on the same scene is `QUEUED`/`RUNNING`/`VALIDATING` — one run per scene at a time. |
| `GET` | `/api/v1/agent-runs/{runId}` | One run (full shape, see below). |
| `POST` | `/api/v1/agent-runs/{runId}/cancel` | Cancel → **200** with the run as `CANCELLED`; **409** when already terminal. |
| `GET` | `/api/v1/agent-runs/{runId}/tools` | The run's tool calls, oldest first. |
| `GET` | `/api/v1/scenes/{sceneId}/agent-runs` | All runs for a scene, newest first. |

Run shape:

```json
{"id": "…", "sceneId": "…", "projectId": "…", "status": "QUEUED",
 "prompt": "Build a living room with a sofa and warm lighting",
 "summary": null, "error": null, "toolCallCount": 0, "durationMs": null,
 "startedAt": null, "finishedAt": null,
 "createdAt": "…", "updatedAt": "…"}
```

Tool-call shape (`arguments`/`result` are JSON objects, not strings):

```json
{"id": "…", "toolName": "add_object",
 "arguments": {"sceneId": "…", "assetId": "sofa", "name": "Sofa", "position": [0, 0.425, 0], "expectedRevision": 1},
 "result": {"sceneId": "…", "revision": 2, "objectId": "…"},
 "status": "OK", "durationMs": 42, "error": null, "createdAt": "…"}
```

## Statuses

`QUEUED → RUNNING → VALIDATING → COMPLETED | FAILED | CANCELLED | PARTIALLY_COMPLETED`

- `COMPLETED` — the model finished and `validate_layout` reports `VALID`.
- `PARTIALLY_COMPLETED` — the tool-call/iteration budget ran out, or issues
  remained after the correction rounds; the summary lists what happened
  (and the issues, when validation failed).
- `FAILED` — the model was unreachable (`Ollama is unavailable…`), layout
  validation itself errored, the run timed out, or an unexpected error
  occurred. `error` carries the message.
- `CANCELLED` — the owner cancelled; the tool calls made so far are kept.

## How a run works (`AgentRunService`)

0. **Pre-run Ollama probe.** Before anything else, the run probes
   Ollama with a short-timeout GET of `{ollama-base-url}/api/tags`
   (`AgentLlmClient.reachabilityError`, production check in
   `OllamaAgentLlmClient`). If Ollama is already down, the run fails
   here with the `Ollama is unavailable…` error — **no checkpoint is
   written and the scene revision is untouched** (a fresh scene stays
   at 0). The probe only covers "down when the run starts": Ollama
   going down between the probe and the first model call, or Ollama up
   with the model missing, still fails after the checkpoint (see step
   1 and "Known issues").
1. **Pre-run checkpoint.** Before the model is consulted, the run writes
   a checkpoint of the current scene (`scene_versions` row + revision
   bump via `SceneDomainService.checkpoint`, as the agent — it bypasses
   the active-run guard, since the run itself is already `RUNNING`).
   The pre-run state is therefore always restorable, even if the run
   fails, is cancelled or times out. A failed pre-run checkpoint fails
   the run before any tool call.
2. Mark `RUNNING` + `startedAt`.
3. Build a per-run `McpAgentClient`: a real `McpSyncClient` over
   Streamable HTTP to `{scenemind.agent.mcp-base-url}/mcp` with the
   calling user's JWT as the Bearer token. The client is closed when
   the run ends. Then `tools/list` discovers the live tools (name +
   description + JSON input schema).
4. Loop (bounded by `max-tool-calls`, `max-iterations`, and the overall
   `run-timeout`): ask the model for **one structured decision** —
   `{"action":"CALL_TOOL","toolName":"…","arguments":{…}}` or
   `{"action":"DONE","summary":"…"}` (see "The model" below). Each
   decision is validated against the **discovered** schema before
   anything executes:
   - unknown tool name, missing required argument, wrong type, or
     unknown property → recorded as a failed (`ERROR`) tool-call
     attempt with a clear message; **never executed**, no result
     fabricated.
   - a repeated identical failed call (same tool + canonical
     arguments) → aborted before execution, recorded with a warning.
   - a valid call executes via the MCP client; the attempt is
     persisted as an `AgentToolCall` row (tool name, validated
     arguments, structured result, duration, status, error).
   - a `STALE_REVISION` error triggers an automatic
     `get_scene_context` re-read (also persisted) so the model can
     retry with the current revision.
5. On `DONE` the orchestrator calls `validate_layout` itself (status
   `VALIDATING`). `VALID` → `COMPLETED` with the model's summary.
   Issues → the model gets the issues and up to `max-validation-rounds`
   correction rounds; issues remaining afterwards →
   `PARTIALLY_COMPLETED` with the issues listed.
6. **Post-run checkpoint.** A `COMPLETED` run writes a checkpoint
   afterwards, so the post-run state is itself a restore point. This is
   best-effort: the run already succeeded, so a checkpoint failure is
   logged and never overturns `COMPLETED`. `FAILED`, `CANCELLED` and
   `PARTIALLY_COMPLETED` runs do **not** get a post-run checkpoint — the
   pre-run checkpoint (step 1) is the restore point for those.
7. Cancellation is cooperative: `POST .../cancel` sets a flag and marks
   the row `CANCELLED` immediately; the loop checks the flag between
   steps and stops promptly. A cancel never overwrites a terminal
   status, and a finishing run never overwrites `CANCELLED`.
8. If the run row disappears mid-run (its project/scene was deleted),
   the loop aborts quietly instead of failing on the foreign key.
9. While a run is active (`QUEUED` / `RUNNING` / `VALIDATING`), human
   REST mutations on the scene are rejected with **409
   `ACTIVE_AGENT_RUN`** (see `docs/api-contracts.md`); the agent's own
   tool calls bypass the guard via the execution context. Checkpoints
   and restores are covered by the same rule. Creating a second run on
   the same scene is rejected the same way (409 `ACTIVE_AGENT_RUN`
   naming the active run), and so is deleting the scene or its project
   while a run is active — cancel the run first, then delete.

No chain-of-thought is persisted: only decisions, tool calls, results,
warnings and status. No secrets or tokens are ever logged or stored.

## The model (`AgentLlmClient` / `OllamaAgentLlmClient`)

The model is behind the `AgentLlmClient` interface (one structured
decision per turn), so the orchestrator is testable without Ollama —
tests inject a stub that emits scripted decisions.

The production implementation asks Ollama (Spring AI
`OllamaChatModel`) with the system prompt below plus the discovered
tool schemas, and parses the reply's JSON envelope. A reply with no
JSON envelope is treated as a `DONE` summary (prose answer). Native
Spring AI tool calling is deliberately **not** used: the envelope keeps
every model decision inspectable before anything executes, which is
what the validation, de-duplication and persistence contract requires.

Ollama is absent in the build VM, so this fails soft exactly like
`POST /api/v1/agent/chat`: any model failure becomes an error starting
`Ollama is unavailable (model qwen2.5:7b, base URL from
OLLAMA_BASE_URL)…`, and the run ends `FAILED` with that error. Health
reports `ollama: DOWN`; everything else keeps working.

### System prompt (exact, `AgentRunService.SYSTEM_PROMPT`)

```
You are the SceneMind scene-building agent. You edit a 3D scene only by calling the MCP tools listed in the user message. You cannot edit the scene any other way.
- Inspect the scene first with get_scene_context before planning any edit.
- Units are meters; rotations are radians; object pivots are the geometric center of the bounding box.
- Use only real asset IDs returned by search_assets — never invent asset IDs.
- Always use the current revision as expectedRevision. After a STALE_REVISION error, re-read the scene with get_scene_context and retry with the current revision.
- Respect room bounds: keep objects inside the room and never intersect walls.
- Never remove objects unrelated to the request.
- After construction, call validate_layout and correct any collisions it reports.
- Never claim success when a tool failed; if a tool reports an error, say so and try a different approach instead of pretending it worked.
- Explain operations the tools cannot do instead of pretending to do them.
- End with a concise final summary of what changed.
```

## Config (`scenemind.agent`, `application.yml`)

| Property | Env var | Default | Meaning |
|---|---|---|---|
| `max-tool-calls` | `AGENT_MAX_TOOL_CALLS` | 25 | Hard cap on tool-call attempts per run (executed + rejected). |
| `max-iterations` | `AGENT_MAX_ITERATIONS` | 25 | Hard cap on model turns per run. |
| `run-timeout` | `AGENT_RUN_TIMEOUT` | 300s | Overall wall-clock budget per run; exceeded → `FAILED`. |
| `mcp-base-url` | `AGENT_MCP_BASE_URL` | `http://[::1]:8080` | Base URL of the backend serving `/mcp` (no trailing path). |
| `max-validation-rounds` | `AGENT_MAX_VALIDATION_ROUNDS` | 3 | `validate_layout` + correction rounds after `DONE`. |

### Which `mcp-base-url` applies where

The agent's MCP client connects to the backend's own `/mcp` over real
HTTP, so the URL must resolve **from inside the backend's own process**:

- **Local dev** (backend run directly, `./mvnw spring-boot:run`): the
  default `http://[::1]:8080` applies. `[::1]` is deliberate — Java TCP
  to `127.0.0.1` is intercepted in the build VM, so the loopback default
  is IPv6 (see `AGENTS.md`).
- **Docker Compose** (`infrastructure/docker-compose.yml`): the backend
  service sets `AGENT_MCP_BASE_URL=http://backend:8080`. Inside Compose
  the backend reaches itself by **service name** (`backend`), not by
  loopback — `http://[::1]:8080` from inside the container would be the
  container's own loopback, which does serve the backend, but the
  service-name form is the explicit, Compose-idiomatic one and is what
  the Compose file pins. The Compose value overrides the
  `application.yml` default via the env var; nothing else changes.
  Verify on the Mac: a run must go `QUEUED → RUNNING → …` (not fail at
  MCP connect) when started under Compose.

Ollama's own settings stay under `spring.ai.ollama` (`OLLAMA_BASE_URL`,
`OLLAMA_MODEL`, default `qwen2.5:7b`, temperature 0.2).

## Concurrency

Runs execute on a dedicated bounded pool (`agentRunExecutor`: 2 core /
4 max threads, queue 10, daemon threads) via `@Async` — never on the
request thread and never on Spring's unbounded default async executor.
The pool is small on purpose: runs are long-lived (LLM + MCP
round-trips) and the model is a single local Ollama instance. All run
mutations are serialized on a per-run lock so a cancel landing mid-run
cannot be overwritten by a stale in-flight save.

One run per scene at a time: `POST .../agent-runs` rejects a second
run with 409 `ACTIVE_AGENT_RUN` while one is `QUEUED`/`RUNNING`/
`VALIDATING` on that scene, and run creation is serialized on a
per-scene lock so two concurrent creates cannot both pass the check on
this instance. The check is best-effort across backend instances (no
DB-level guard); the deployment runs a single backend, so this is a
documented limitation, not a live hole — see "Known issues". The same
applies to the delete guard: scene/project delete is rejected with 409
`ACTIVE_AGENT_RUN` while a run is active, but a run created in the
tiny check-then-delete window is still covered by the quiet-abort path
(step 8 above), never by a loud failure.

## Persistence (Flyway V3)

`agent_runs`: `summary`, `error`, `started_at`, `finished_at`,
`duration_ms`, `tool_call_count` added to the V1 table.
`agent_tool_calls`: `status` (`OK`/`ERROR`), `duration_ms`, `error`
added. Entities `AgentRun` / `AgentToolCall` + Spring Data
repositories in `com.scenemind.agent`.

## Lighting

The living-room prompt's "warm lighting" is served by the ninth MCP
tool `update_lighting` (see `docs/mcp-tools.md` §9): it wraps
`SceneDomainService.updateLighting` (ambient/directional merge +
schema re-validation) with the same revision guard and structured
errors as the other mutation tools — e.g. ambient `#ffd9a0` at 0.9
with a warm directional `#fff2dd`.

## Testing

```bash
cd backend
./mvnw test                                  # full suite (91 tests)
./mvnw -Dtest='AgentRunApiTest,AgentRunOrchestratorTest,McpAgentClientTest' test
```

- `AgentRunApiTest` — Ollama down: create → 202 `QUEUED` → `FAILED`
  with the `Ollama is unavailable` error, rows persisted, no tool
  calls, and the scene revision untouched (no pre-run checkpoint);
  cross-owner 404, cancel-on-terminal 409, blank prompt 400.
- `AgentRunConcurrencyTest` — stubbed LLM held in `RUNNING`: a second
  run on the same scene → 409 `ACTIVE_AGENT_RUN` naming the active
  run; a new run is accepted once the previous one is terminal;
  scene and project delete during an active run → 409
  `ACTIVE_AGENT_RUN`, and succeed once the run is terminal.
- `AgentRunCheckpointTest` — pre-run checkpoint before any tool call,
  post-run checkpoint on `COMPLETED` only; a run whose first model
  call fails after a passed probe still writes only the pre-run
  checkpoint (the residual probe-gap case).
- `AgentRunOrchestratorTest` — stubbed LLM, real MCP: stops at
  `max-tool-calls`, invalid args + unknown tool recorded not executed
  (scene untouched at revision 0), cancel of a `RUNNING` run keeps the
  tool calls made so far.
- `McpAgentClientTest` — the agent client over the real protocol:
  discover 9 tools, drive context → search → add → validate → save,
  confirm the persisted scene via REST; stale revision is a structured
  failure outcome, never an exception.

## Known issues / not yet verified

- **Ollama BLOCKED in this VM** (no binary, nothing on `:11434`), so
  no real model round-trip has run here: every live-model behavior
  (envelope parsing, correction rounds, `PARTIALLY_COMPLETED` on a
  real layout) is covered by the stubbed-LLM tests, not by a real
  model. To verify on the Mac: `ollama serve` + `ollama pull
  qwen2.5:7b`, then a living-room prompt should complete with a
  `VALID` layout; watch for the model ignoring the JSON envelope
  (treated as a prose `DONE` summary — the run then completes without
  tool calls, which the summary will show).
- **GET `/mcp` stream 403 noise (pre-existing, Day 2):** the MCP
  client's long-lived GET stream requests are denied by Spring
  Security (`AuthorizationDeniedException`, "response is already
  committed") even though the POST calls with the same request
  customizer succeed — 32 occurrences in the logs of a single
  `McpVerificationClientTest` run, which predates the agent work.
  The tools themselves work; the noise is unchanged by the agent
  work and is not investigated here.
- **Test teardown ordering matters:** the cancel test must let the run
  thread finish its post-cancel validation and close its MCP client
  before the project is deleted; deleting the project first used to
  fail the run's next tool-call insert on the FK (now aborts quietly
  in the service) and left Tomcat's graceful shutdown waiting out its
  30s grace period on the leftover MCP stream.
- The run's MCP client connects to `mcp-base-url` over real HTTP, so
  in Docker Compose that URL must resolve to the backend from inside
  its own container (the `[::1]:8080` default works for a local dev
  run; verify in Compose on the Mac). Compose now pins
  `AGENT_MCP_BASE_URL=http://backend:8080` on the backend service — see
  "Which `mcp-base-url` applies where" above.
- **Concurrent-run and delete guards are single-instance checks.**
  The second-run 409 and the scene/project delete 409 both read the
  committed run rows and (for creates) serialize on a per-scene
  in-memory lock, so they are airtight on one backend — the deployment
  runs a single backend. Across two backend instances, two creates (or
  a create racing a delete) could both pass the check; there is no
  DB-level guard (a partial unique index on `agent_runs` for active
  statuses would close it). A run created in the delete race still
  aborts quietly via the run-gone path, never loudly.
- **Pre-run probe gap.** The Ollama probe runs once, before the
  pre-run checkpoint. Ollama going down between the probe and the
  first model call — or Ollama up with the model missing — still fails
  the run after the checkpoint, with the revision bumped (exactly the
  old behavior for that case). The probe only removes the bump when
  Ollama is already down at run start.

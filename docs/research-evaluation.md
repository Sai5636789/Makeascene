# Research evaluation — A-vs-B (direct LLM scene JSON vs MCP agentic)

Status: **harness built; execution PENDING.** No live-model numbers exist
yet. Ollama is absent in this VM (no binary, nothing on `:11434`), so the
5 verification prompts have never run against a live model — each is
**UNVERIFIED**, as recorded since Day 3. This document describes the
harness, the prompt set, and the metrics so the comparison can be run on
Sai's Mac, where Ollama exists. Nothing in this file is a result.

## Question

Does the MCP agentic path (approach B — the Day 3 orchestrator: model
calls tools, the backend validates, the agent corrects) build better
scenes than asking the same model to emit a whole scene document in one
reply (approach A — direct LLM scene JSON)? "Better" is measured, not
asserted: see Metrics.

## Harness

`benchmarks/run_evaluation.py` (Python 3.11+, stdlib only, no
dependencies) + `benchmarks/prompts.json` + `benchmarks/README.md`.

- **Approach A** — one Ollama chat call per prompt with
  `DIRECT_JSON_SYSTEM_PROMPT` (full scene contract: schema v1, meters /
  radians, pivot = bounding-box center, only real catalog asset ids, room
  built as Floor + 4 walls, furniture on the floor, ≥ 0.02 m clearance).
  The reply's first `{...}` block is parsed as the scene document, PUT
  to a fresh scene, and scored with the backend's own `validate_layout`.
  No tools, no correction loop: what the model emits is what is scored.
- **Approach B** — the same prompt through the production orchestrator:
  `POST /api/v1/scenes/{id}/agent-runs`, polled to a terminal status
  (up to 330 s). Metrics come from the run row (`status`, `durationMs`,
  `toolCallCount`, `error`), its persisted tool calls, the persisted
  scene, and a final `validate_layout` after the run ends.
- **Same model** (default `qwen2.5:7b`, `--model`), **same catalog**
  (fetched live from `GET /api/v1/assets` at run start), **same
  constraints** (room bounds, meters/radians, revision discipline —
  every mutation carries the current `expectedRevision`; a stale
  revision is a real failure, not papered over).
- **Isolation:** one scratch project + scene per (prompt, approach)
  under the demo account, deleted afterwards. p3/p5 start from the p1
  living room; p4 starts from a deliberately colliding scene — built
  identically for both approaches by `setup_scene_for()` in the harness.
- **Outputs:** `benchmarks/results/eval-<mode>-<UTC-timestamp>.csv` and
  `.json`, fixed columns (see `benchmarks/README.md`). A prompt that
  could not run is a `PENDING` row with the reason in `error` — never a
  zero, never an invented number.

### Modes

| Mode | Needs | Result honesty |
|---|---|---|
| `dry-run` | nothing | Canned fixtures through the metric code; proves the harness runs. Verified 2026-11-30 in this VM: 10 rows, all 17 columns, exit 0. |
| `stub` | backend running | Deterministic scripted stand-in for the model. A replays a canned valid scene JSON (built from the catalog); B replays the orchestrator's MCP tool sequence over the real `/mcp` endpoint (initialize → get_scene_context → create_room → add_object × n → update_lighting → validate_layout → save_scene, plus the p4 suggest → move → revalidate correction). Rows are labelled `model="stub (no live model)"` — harness smoke-test results, not model results. |
| `live` | backend + Ollama on the host | The real comparison. Preflight: if Ollama is unreachable the harness writes all rows `PENDING` with the reason and exits 2 — no numbers are produced. |

## Prompt set (the 5 Day 3 verification prompts)

1. **p1-living-room** — "Create a 6×5 m living room with a sofa, coffee
   table, TV, two plants and warm lighting" (fresh build; warm lighting =
   ambient `#ffd9a0` at 0.9, directional `#fff2dd`).
2. **p2-office** — "Create an office with 4 desks, 4 chairs and a
   bookshelf" (fresh build).
3. **p3-move-sofa** — "Move the sofa closer to the TV and make it dark
   blue" (edit of the p1 living room).
4. **p4-fix-overlap** — "Find the overlapping furniture and correct the
   layout" (starts from two sofas at the same position).
5. **p5-floor-lamps** — "Add two floor lamps near the sofa" (edit of the
   p1 living room).

Expected assets per prompt are listed in `benchmarks/prompts.json` as a
reading checklist only — the harness never scores against them; every
metric comes from the backend's validation and the persisted scene.

## Metrics (per prompt, per approach)

| Metric | Definition | Source |
|---|---|---|
| `status` | Run outcome: `COMPLETED` / `PARTIALLY_COMPLETED` / `FAILED` / `PENDING` | Run row (B) / PUT + validate outcome (A) |
| `created_objects` | Objects in the persisted scene at the end | `GET /api/v1/scenes/{id}` |
| `invalid_asset_refs` | Objects with `type: "asset"` whose `assetId` is not in the live catalog | Persisted scene vs catalog |
| `collisions` | Issues in the final validation whose type contains `COLLISION` | `validate_layout` |
| `boundary_violations` | Issues whose type contains `OUT_OF_BOUNDS` / `BOUND` | `validate_layout` |
| `unsupported_placements` | Issues whose type contains `UNSUPPORTED` (floating objects) | `validate_layout` |
| `warnings` | Any other issue type (e.g. `PARTIAL_SUPPORT`) | `validate_layout` |
| `success` | 1 only when the run finished **and** final validation is `VALID`; else 0 | Derived |
| `duration_ms` | Wall time of the whole attempt (B: the run's own `durationMs` when present) | Run row / harness timer |
| `tool_calls` | Tool-call attempts (B only; A makes none by design) | Run row / `GET .../tools` |
| `corrections` | Validation-driven fix rounds (B: `validate_layout` calls beyond the first; stub-B p3/p4/p5 count the corrective tool call) | Tool calls |
| `final_validation` | `VALID` / `WARNING` / `INVALID` from the final validation | `validate_layout` |
| `error` | Failure / PENDING reason, verbatim where the backend supplies it | Run row / harness |

### What the comparison can and cannot show

- It **can** show, for the same model and prompts: which approach more
  often ends `VALID`, which invents fewer asset ids, which collides less,
  and what the agentic path costs in time and tool calls.
- It **cannot** show anything about model quality in general: one model
  (`qwen2.5:7b`), five prompts, one run each. Re-running with `--model`
  and repeating prompts is needed before any general claim. The harness
  records the model per row so repeats are comparable.
- Approach A has no correction loop by design — that asymmetry *is* the
  experiment (does validation + correction earn its cost?), not a bug in
  the harness. Approach B's pre-run checkpoint bumps the revision by 1
  before the model is consulted — except when Ollama is already down at
  run start, where the pre-run probe (final audit) fails the run first
  and the revision is untouched; the harness reads the final scene, so
  the bump does not affect any metric either way.

## How to run it on the Mac

```bash
ollama serve
ollama pull qwen2.5:7b
docker compose -f infrastructure/docker-compose.yml up --build
# in another terminal, from the repo root:
python3 benchmarks/run_evaluation.py --mode live --model qwen2.5:7b
# results land in benchmarks/results/eval-live-<timestamp>.csv/.json
```

Health check first: `GET /api/v1/health` should show `ollama: UP`.
If Ollama is down the harness exits 2 with all rows `PENDING` — start
Ollama and re-run; do not hand-edit the CSV.

## Honest status (2026-11-30, this VM)

- Harness built: `benchmarks/run_evaluation.py`, `benchmarks/prompts.json`,
  `benchmarks/README.md`, this document.
- `dry-run` verified: 10 rows (5 prompts × 2 approaches), all 17
  columns, exit 0. Fixture values are canned and labelled `dry-run`.
- `stub` mode: **verified 2026-11-30 against the live backend** (this VM,
  backend from this branch): 10/10 rows `COMPLETED`, final validation
  `VALID` on all 10, 0 collisions / 0 boundary violations / 0 invalid
  asset refs; stub-A 504–1,198 ms per prompt, stub-B 788–2,627 ms with
  5–13 tool calls. Results file:
  `benchmarks/results/eval-stub-verify.csv` (+ `.json`). These are
  harness smoke-test numbers (`model="stub (no live model)"`), not model
  results — the stub scenes are valid by construction. The stub run
  caught and fixed three real harness bugs before it went green (wrong
  PUT route, MCP notification sent with an id, SSE framing on `/mcp`).
- `live` execution: **PENDING** — Ollama is absent in this VM (no
  binary, nothing on `:11434`; `curl` exits 7, connection refused).
  No model was installed, none was attempted, no live numbers exist.
- All 5 verification prompts remain **UNVERIFIED** against a live model.
- Final verification (2026-11-30, merged main) re-confirmed this status:
  nothing about the harness changed — no new numbers were produced, and
  none are claimed. The next step is the Mac run above, not another
  harness change.

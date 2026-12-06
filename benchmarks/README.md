# Research evaluation harness — A-vs-B

`run_evaluation.py` compares two ways of building a scene from the same
prompt with the same model:

- **A — direct LLM scene JSON (baseline):** the model is asked to emit one
  complete scene document as JSON. The harness PUTs it and scores it with
  the backend's own `validate_layout`.
- **B — MCP agentic (Day 3 orchestrator):** the prompt goes through
  `POST /api/v1/scenes/{id}/agent-runs`, which drives the model through
  the genuine MCP client (tools → validate → correct), with the same
  revision discipline and room bounds as a human editor.

Same model (default `qwen2.5:7b`, `--model`), same asset catalog (fetched
live from `GET /api/v1/assets`), same constraints (meters/radians, room
bounds, `expectedRevision`).

## Modes

| Mode | Needs | What it proves |
|---|---|---|
| `dry-run` | nothing (no network) | Harness logic, metric bucketing, CSV/JSON writers |
| `stub` | backend running | Full pipeline against the real backend with a deterministic scripted stand-in for the model (approach B replays the orchestrator's MCP tool sequence over real `/mcp`) |
| `live` | backend + Ollama on the host | The real comparison. If Ollama is unreachable, **no numbers are produced** — every row is recorded `PENDING` with the reason and the run exits 2 |

Stub and dry-run rows are labelled `model="stub (no live model)"` /
`model="dry-run"` and must never be quoted as model results.

## Run it

```bash
# 0. No-network smoke test (works anywhere)
python3 benchmarks/run_evaluation.py --mode dry-run

# 1. Start the backend (Mac: docker compose also works — then use
#    --base-url http://localhost:8080)
cd backend && ./mvnw spring-boot:run

# 2. Stub mode — real backend, no model
python3 benchmarks/run_evaluation.py --mode stub --base-url http://[::1]:8080

# 3. Live mode — needs Ollama on the host first
ollama serve
ollama pull qwen2.5:7b
python3 benchmarks/run_evaluation.py --mode live --model qwen2.5:7b

# One prompt only (e.g. re-run the living room after a fix)
python3 benchmarks/run_evaluation.py --mode live --prompts p1-living-room
```

Each run writes `benchmarks/results/eval-<mode>-<UTC-timestamp>.csv` and
`.json` (override with `--out <base-path>`). The harness creates scratch
projects named `eval-*` under the demo account and deletes them afterwards.

## Prompt set

`prompts.json` — the 5 Day 3 verification prompts (see
`docs/research-evaluation.md` for the list and the per-prompt setup:
p1/p2 are fresh builds, p3/p5 edit the p1 living room, p4 starts from a
deliberately colliding scene).

## Output columns

`prompt_id, prompt, approach, model, status, created_objects,
invalid_asset_refs, collisions, boundary_violations,
unsupported_placements, warnings, success, duration_ms, tool_calls,
corrections, final_validation, error`

- `success` = 1 only when the run finished and final validation is `VALID`.
- `tool_calls` — approach B only (approach A makes no tool calls by
  design); `corrections` counts validation-driven fix rounds (approach B:
  `validate_layout` calls beyond the first; stub-B p4/p3/p5 count the
  corrective `update_object`/`add_object` calls).
- `status` — `COMPLETED` / `PARTIALLY_COMPLETED` / `FAILED` / `PENDING`
  (PENDING = could not run; see `error`).
- Metric definitions live in `docs/research-evaluation.md`.

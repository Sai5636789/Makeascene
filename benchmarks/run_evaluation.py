#!/usr/bin/env python3
"""SceneMind AI research evaluation harness — A-vs-B (direct LLM scene JSON vs MCP agentic).

Approach A (baseline): the model is asked to emit a FULL scene document as
JSON in one reply (direct Ollama chat, no tools). The harness creates a fresh
scene, PUTs the document, and scores it with the backend's own
POST /api/v1/scenes/{id}/validate.

Approach B (agentic): the same prompt goes through the Day 3 orchestrator —
POST /api/v1/scenes/{id}/agent-runs — which drives the model through the
genuine MCP client (get_scene_context, search_assets, create_room,
add_object, update_object, validate_layout, save_scene, update_lighting),
validates, and corrects. Metrics come from the run row, its tool calls, the
persisted scene, and a final validate_layout.

Same model (default qwen2.5:7b, --model), same asset catalog (fetched live
from GET /api/v1/assets), same constraints (room bounds, meters/radians,
revision discipline — every mutation carries the current expectedRevision).

Modes:
  live     — real Ollama + real backend. Preflight checks Ollama first: if
             it is unreachable, NO numbers are produced; every row is
             recorded PENDING with the reason and the run exits 2.
  stub     — no live model. A deterministic scripted responder stands in
             for the model: approach A returns a canned valid scene JSON
             built from the catalog, approach B replays a scripted MCP
             tool sequence over the REAL backend (/mcp JSON-RPC). This
             proves the harness, the metric collection and the CSV/JSON
             writers end to end without Ollama. Stub rows are labelled
             model="stub (no live model)" and must never be quoted as
             model results.
  dry-run  — no network at all. Canned fixtures flow through the same
             metric computation and writers, proving the harness logic
             in a bare checkout. Output is labelled model="dry-run".

Outputs: one CSV and one JSON file per run under benchmarks/results/
(default names include a UTC timestamp). Columns are fixed — see
CSV_COLUMNS. NEVER fabricate numbers: a prompt that could not run is a
PENDING row, not a zero.

Requires: Python 3.11+ (stdlib only — urllib, json, csv, argparse).
Live/stub modes need the backend running (./mvnw spring-boot:run or
docker compose) with the demo account seeded (demo@scenemind.local /
DemoPass123!). Live mode additionally needs Ollama on the host
(ollama serve + ollama pull qwen2.5:7b).

Usage:
  python3 benchmarks/run_evaluation.py --mode dry-run
  python3 benchmarks/run_evaluation.py --mode stub --base-url http://[::1]:8080
  python3 benchmarks/run_evaluation.py --mode live  --model qwen2.5:7b
"""

from __future__ import annotations

import argparse
import csv
import json
import sys
import time
import urllib.error
import urllib.request
import uuid
from datetime import datetime, timezone
from pathlib import Path

HERE = Path(__file__).resolve().parent
PROMPTS_FILE = HERE / "prompts.json"
RESULTS_DIR = HERE / "results"

DEMO_EMAIL = "demo@scenemind.local"
DEMO_PASSWORD = "DemoPass123!"

# Fixed output columns — a reader must be able to diff runs by column name.
CSV_COLUMNS = [
    "prompt_id", "prompt", "approach", "model", "status",
    "created_objects", "invalid_asset_refs", "collisions",
    "boundary_violations", "unsupported_placements", "warnings",
    "success", "duration_ms", "tool_calls", "corrections",
    "final_validation", "error",
]

# How long to wait for an agent run before giving up (ms). The backend's
# own run timeout is 300 s; the harness polls a little longer than that.
RUN_POLL_TIMEOUT_MS = 330_000
RUN_POLL_INTERVAL_S = 2.0

DIRECT_JSON_SYSTEM_PROMPT = """\
You are a 3D scene designer. Reply with EXACTLY ONE JSON object and no other
text: a complete SceneMind scene document for the user's request.

Rules (violating them fails validation):
- Units are meters; rotations are radians; every object pivot is the
  geometric center of its bounding box.
- "schemaVersion": 1, "revision": 0, "units": "meters". "objects" is a list; each object has
  "id" (a fresh UUID string), "name", "type" ("asset" for catalog items,
  otherwise "box" | "sphere" | "cylinder" | "plane" | "cone"), "position"
  [x, y, z], "rotation" [rx, ry, rz], "scale" [sx, sy, sz] (each > 0),
  "dimensions" ({"width","height","depth"} for boxes, {"radius"} for spheres),
  "material": {"color": "#rrggbb", "metalness": 0, "roughness": 0.8,
  "opacity": 1}, "visible": true.
- For catalog furniture use "type": "asset" and "assetId" set to one of the
  asset ids listed below — NEVER invent an asset id. Asset objects get their
  dimensions from the catalog; copy the catalog dimensions into
  "dimensions" anyway.
- Build the room first as plain objects: a "Floor" plane (10x10 or the room
  size, rotation [-1.5707963, 0, 0], position y 0) and four "Wall ..." boxes
  on the floor edges. Keep every object inside the room and never let
  furniture intersect walls or each other. Rest furniture on the floor:
  y = height / 2. Keep at least 0.02 m clearance between objects that touch.
- "lighting": {"ambient": {"color": "#ffffff", "intensity": 0.6},
  "directional": {"color": "#ffffff", "position": [5, 8, 5], "intensity": 1.2,
  "castShadow": true}} unless the request asks for different lighting.
- "environment": {"gridSize": 20, "gridVisible": true,
  "backgroundColor": "#1a1d21"}.
- "name": a short scene name.
"""

# ---------------------------------------------------------------------------
# HTTP helpers (stdlib only)
# ---------------------------------------------------------------------------

def http_json(method: str, url: str, body: dict | None = None,
              headers: dict | None = None, timeout_s: float = 30.0):
    """One JSON request. Returns (status, parsed_json_or_None). Raises on
    transport failure; HTTP error statuses are returned, not raised, so the
    caller can record the backend's own error body."""
    data = json.dumps(body).encode() if body is not None else None
    req = urllib.request.Request(url, data=data, method=method)
    req.add_header("Content-Type", "application/json")
    req.add_header("Accept", "application/json")
    for k, v in (headers or {}).items():
        req.add_header(k, v)
    try:
        with urllib.request.urlopen(req, timeout=timeout_s) as resp:
            raw = resp.read().decode()
            return resp.status, (json.loads(raw) if raw.strip() else None)
    except urllib.error.HTTPError as e:
        raw = e.read().decode()
        try:
            return e.code, (json.loads(raw) if raw.strip() else None)
        except json.JSONDecodeError:
            return e.code, {"raw": raw}
    except (urllib.error.URLError, TimeoutError, ConnectionError) as e:
        raise ConnectionError(f"{method} {url}: {e}") from e


class Backend:
    """Minimal client for the SceneMind REST + MCP APIs used by the harness."""

    def __init__(self, base_url: str):
        self.base = base_url.rstrip("/")
        self.token: str | None = None
        self.session_id: str | None = None  # MCP session header, set by initialize

    def auth_headers(self) -> dict:
        return {"Authorization": f"Bearer {self.token}"} if self.token else {}

    def login(self) -> None:
        status, body = http_json("POST", f"{self.base}/api/v1/auth/login",
                                 {"email": DEMO_EMAIL, "password": DEMO_PASSWORD})
        if status != 200 or not body or "token" not in body:
            raise RuntimeError(f"demo login failed: HTTP {status}: {body}")
        self.token = body["token"]

    def health(self) -> dict:
        _, body = http_json("GET", f"{self.base}/api/v1/health")
        return body or {}

    def catalog(self) -> list[dict]:
        status, body = http_json("GET", f"{self.base}/api/v1/assets",
                                 headers=self.auth_headers())
        if status != 200:
            raise RuntimeError(f"GET /api/v1/assets failed: HTTP {status}: {body}")
        return body if isinstance(body, list) else body.get("assets", [])

    def create_project_and_scene(self, name: str) -> tuple[str, str]:
        status, project = http_json("POST", f"{self.base}/api/v1/projects",
                                    {"name": f"eval-{name}-{uuid.uuid4().hex[:6]}"},
                                    headers=self.auth_headers())
        if status not in (200, 201):
            raise RuntimeError(f"create project failed: HTTP {status}: {project}")
        status, scene = http_json(
            "POST", f"{self.base}/api/v1/projects/{project['id']}/scenes",
            {"name": name}, headers=self.auth_headers())
        if status not in (200, 201):
            raise RuntimeError(f"create scene failed: HTTP {status}: {scene}")
        return project["id"], scene["id"]

    def delete_project(self, project_id: str) -> None:
        try:
            http_json("DELETE", f"{self.base}/api/v1/projects/{project_id}",
                      headers=self.auth_headers())
        except Exception:
            pass  # best-effort cleanup; a leftover scratch project is harmless

    def get_scene(self, scene_id: str) -> dict:
        status, body = http_json("GET", f"{self.base}/api/v1/scenes/{scene_id}",
                                 headers=self.auth_headers())
        if status != 200:
            raise RuntimeError(f"GET scene failed: HTTP {status}: {body}")
        return body

    def put_scene(self, project_id: str, scene_id: str, document: dict, revision: int) -> tuple[int, dict | None]:
        # Full-document save lives on the project-scoped route, not
        # /api/v1/scenes/{id} (that path has GET/objects/validate only —
        # a PUT there is a 500 "method not supported"). The stored
        # document must carry its sceneId and units (the JSON Schema
        # requires both); the harness injects them so a model reply that
        # omits them still saves.
        return http_json("PUT", f"{self.base}/api/v1/projects/{project_id}/scenes/{scene_id}",
                         {**document, "revision": revision,
                          "sceneId": scene_id, "units": "meters"},
                         headers=self.auth_headers())

    def validate(self, scene_id: str) -> dict:
        status, body = http_json("POST", f"{self.base}/api/v1/scenes/{scene_id}/validate",
                                 {}, headers=self.auth_headers())
        if status != 200:
            raise RuntimeError(f"validate failed: HTTP {status}: {body}")
        return body or {}

    def start_agent_run(self, scene_id: str, prompt: str) -> dict:
        status, body = http_json("POST", f"{self.base}/api/v1/scenes/{scene_id}/agent-runs",
                                 {"prompt": prompt}, headers=self.auth_headers())
        if status != 202:
            raise RuntimeError(f"start agent run failed: HTTP {status}: {body}")
        return body

    def get_run(self, run_id: str) -> dict:
        status, body = http_json("GET", f"{self.base}/api/v1/agent-runs/{run_id}",
                                 headers=self.auth_headers())
        if status != 200:
            raise RuntimeError(f"GET run failed: HTTP {status}: {body}")
        return body

    def get_run_tools(self, run_id: str) -> list[dict]:
        status, body = http_json("GET", f"{self.base}/api/v1/agent-runs/{run_id}/tools",
                                 headers=self.auth_headers())
        if status != 200:
            raise RuntimeError(f"GET run tools failed: HTTP {status}: {body}")
        return body if isinstance(body, list) else []

    # -- MCP over Streamable HTTP (JSON-RPC). Two framings exist on /mcp:
    # initialize returns plain JSON; tools/list and tools/call return SSE
    # (text/event-stream, one `data:` line carrying the JSON-RPC response,
    # stream left open). mcp_call reads the first complete response and
    # closes the connection — it never reads to EOF on an SSE stream.
    # Notifications (no "id") get a bare 202 with no body.
    def mcp_call(self, method: str, params: dict | None = None,
                 notification: bool = False) -> dict:
        import http.client
        from urllib.parse import urlsplit

        parts = urlsplit(self.base)
        host, port = parts.hostname, parts.port or (443 if parts.scheme == "https" else 80)
        conn_cls = http.client.HTTPSConnection if parts.scheme == "https" else http.client.HTTPConnection
        conn = conn_cls(host, port, timeout=30)
        body: dict = {"jsonrpc": "2.0", "method": method}
        if not notification:
            body["id"] = uuid.uuid4().hex[:8]
        if params is not None:
            body["params"] = params
        headers = {"Content-Type": "application/json",
                   "Accept": "application/json, text/event-stream"}
        headers.update(self.auth_headers())
        if self.session_id:
            headers["Mcp-Session-Id"] = self.session_id
        try:
            conn.request("POST", "/mcp", body=json.dumps(body), headers=headers)
            resp = conn.getresponse()
            if notification:
                resp.read()
                if resp.status not in (200, 202):
                    raise RuntimeError(f"MCP {method} failed: HTTP {resp.status}")
                return {}
            if resp.status not in (200, 202):
                raise RuntimeError(f"MCP {method} failed: HTTP {resp.status}: {resp.read().decode()[:500]}")
            content_type = resp.getheader("Content-Type") or ""
            if "text/event-stream" in content_type:
                payload = None
                while True:
                    line = resp.readline()
                    if not line:
                        break
                    if line.startswith(b"data:"):
                        payload = json.loads(line[5:].decode())
                        break
                if payload is None:
                    raise RuntimeError(f"MCP {method}: SSE stream ended with no data frame")
            else:
                payload = json.loads(resp.read().decode() or "{}")
            if isinstance(payload, dict) and "result" in payload:
                return payload["result"]
            if isinstance(payload, dict) and "error" in payload:
                raise RuntimeError(f"MCP {method} error: {payload['error']}")
            return payload or {}
        finally:
            conn.close()

    def mcp_initialize(self) -> None:
        """initialize (plain JSON; captures the mcp-session-id header) +
        notifications/initialized (a true notification: no id, bare 202)."""
        import http.client
        from urllib.parse import urlsplit

        parts = urlsplit(self.base)
        host, port = parts.hostname, parts.port or (443 if parts.scheme == "https" else 80)
        conn_cls = http.client.HTTPSConnection if parts.scheme == "https" else http.client.HTTPConnection
        conn = conn_cls(host, port, timeout=30)
        payload = json.dumps({"jsonrpc": "2.0", "id": "init",
                              "method": "initialize",
                              "params": {"protocolVersion": "2025-03-26",
                                         "capabilities": {},
                                         "clientInfo": {"name": "scenemind-eval", "version": "0.1"}}})
        headers = {"Content-Type": "application/json", "Accept": "application/json, text/event-stream"}
        headers.update(self.auth_headers())
        try:
            conn.request("POST", "/mcp", body=payload, headers=headers)
            resp = conn.getresponse()
            raw = resp.read()
            if resp.status != 200:
                raise RuntimeError(f"MCP initialize failed: HTTP {resp.status}: {raw[:500]!r}")
            session = resp.getheader("mcp-session-id") or resp.getheader("Mcp-Session-Id")
            if session:
                self.session_id = session
        finally:
            conn.close()
        self.mcp_call("notifications/initialized", notification=True)

    def mcp_tool(self, tool_name: str, arguments: dict) -> dict:
        result = self.mcp_call("tools/call", {"name": tool_name, "arguments": arguments})
        content = result.get("content", [])
        text = "".join(c.get("text", "") for c in content if isinstance(c, dict))
        try:
            parsed = json.loads(text) if text.strip() else {}
        except json.JSONDecodeError:
            parsed = {"raw": text}
        if result.get("isError"):
            parsed = dict(parsed) if isinstance(parsed, dict) else {"raw": parsed}
            parsed["_isError"] = True
        return parsed


class Ollama:
    """Minimal Ollama chat client (live mode only)."""

    def __init__(self, base_url: str, model: str):
        self.base = base_url.rstrip("/")
        self.model = model

    def reachable(self) -> tuple[bool, str]:
        try:
            status, body = http_json("GET", f"{self.base}/api/tags", timeout_s=5)
            return (status == 200, f"HTTP {status}" if status != 200 else "ok")
        except Exception as e:
            return False, str(e)

    def has_model(self) -> bool:
        try:
            _, body = http_json("GET", f"{self.base}/api/tags", timeout_s=10)
            models = (body or {}).get("models", [])
            return any(m.get("name", "").startswith(self.model) for m in models)
        except Exception:
            return False

    def chat_once(self, system: str, user: str, timeout_s: float = 300.0) -> str:
        status, body = http_json("POST", f"{self.base}/api/chat",
                                 {"model": self.model, "stream": False,
                                  "messages": [{"role": "system", "content": system},
                                               {"role": "user", "content": user}]},
                                 timeout_s=timeout_s)
        if status != 200:
            raise RuntimeError(f"Ollama /api/chat failed: HTTP {status}: {body}")
        content = (body or {}).get("message", {}).get("content", "")
        if not content:
            raise RuntimeError(f"Ollama returned an empty reply: {body}")
        return content


# ---------------------------------------------------------------------------
# Metrics — one definition, shared by every mode
# ---------------------------------------------------------------------------

def count_issue_types(validation: dict) -> dict:
    """Bucket a validate_layout response into the harness's metric counts.

    Backend issue types (docs/mcp-tools.md + spatial service): COLLISION,
    OUT_OF_BOUNDS, UNSUPPORTED_PLACEMENT, PARTIAL_SUPPORT, plus any other
    type, which lands in 'warnings' rather than being dropped silently.
    """
    counts = {"collisions": 0, "boundary_violations": 0,
              "unsupported_placements": 0, "warnings": 0}
    for issue in validation.get("issues", []) or []:
        t = str(issue.get("type", "")).upper()
        if "COLLISION" in t:
            counts["collisions"] += 1
        elif "OUT_OF_BOUNDS" in t or "BOUND" in t:
            counts["boundary_violations"] += 1
        elif "UNSUPPORTED" in t:
            counts["unsupported_placements"] += 1
        else:
            counts["warnings"] += 1
    if validation.get("status") == "WARNING" and not validation.get("issues"):
        counts["warnings"] += 1
    return counts


def invalid_asset_refs(scene: dict, catalog_ids: set[str]) -> int:
    bad = 0
    for obj in scene.get("objects", []) or []:
        asset_id = obj.get("assetId")
        if obj.get("type") == "asset" and asset_id and asset_id not in catalog_ids:
            bad += 1
    return bad


def empty_row(prompt: dict, approach: str, model: str) -> dict:
    return {"prompt_id": prompt["id"], "prompt": prompt["prompt"],
            "approach": approach, "model": model, "status": "PENDING",
            "created_objects": 0, "invalid_asset_refs": 0, "collisions": 0,
            "boundary_violations": 0, "unsupported_placements": 0,
            "warnings": 0, "success": 0, "duration_ms": None,
            "tool_calls": 0, "corrections": 0, "final_validation": "",
            "error": ""}


def scene_document(scene_response: dict) -> dict:
    """GET /api/v1/scenes/{id} returns a wrapper
    {id, projectId, name, revision, state: {...document...}} — the objects
    live under `state`, not at the top level."""
    state = scene_response.get("state")
    return state if isinstance(state, dict) else scene_response


def parse_scene_json(reply: str) -> dict:
    """First {...} block of a model reply, parsed as JSON. Raises on failure
    — an unparsable reply is a failed approach-A attempt, not a scene."""
    start, end = reply.index("{"), reply.rindex("}")
    return json.loads(reply[start:end + 1])


def new_scene_document(name: str, objects: list[dict]) -> dict:
    return {"name": name, "schemaVersion": 1, "revision": 0, "objects": objects,
            "lighting": {"ambient": {"color": "#ffffff", "intensity": 0.6},
                         "directional": {"color": "#ffffff", "position": [5, 8, 5],
                                         "intensity": 1.2, "castShadow": True}},
            "environment": {"gridSize": 20, "gridVisible": True,
                            "backgroundColor": "#1a1d21"}}


def room_objects(width: float, depth: float, height: float = 2.7) -> list[dict]:
    """Floor + 4 walls, same convention as SceneDomainService.createRoom."""
    t = 0.15
    def obj(name, typ, pos, rot, dims, color="#ddd6c9"):
        return {"id": str(uuid.uuid4()), "name": name, "type": typ,
                "position": pos, "rotation": rot, "scale": [1, 1, 1],
                "dimensions": dims,
                "material": {"color": color, "metalness": 0, "roughness": 0.8, "opacity": 1},
                "visible": True}
    return [
        obj("Floor", "plane", [0, 0, 0], [-1.5707963, 0, 0],
            {"width": width, "height": depth}, "#9c7b54"),
        obj("Wall North", "box", [0, height / 2, -depth / 2], [0, 0, 0],
            {"width": width + 2 * t, "height": height, "depth": t}),
        obj("Wall South", "box", [0, height / 2, depth / 2], [0, 0, 0],
            {"width": width + 2 * t, "height": height, "depth": t}),
        obj("Wall East", "box", [width / 2, height / 2, 0], [0, 0, 0],
            {"width": t, "height": height, "depth": depth}),
        obj("Wall West", "box", [-width / 2, height / 2, 0], [0, 0, 0],
            {"width": t, "height": height, "depth": depth}),
    ]


def asset_object(catalog_entry: dict, name: str, position: list[float]) -> dict:
    dims = catalog_entry["dimensions"]
    return {"id": str(uuid.uuid4()), "name": name, "type": "asset",
            "assetId": catalog_entry["id"], "position": position,
            "rotation": [0, 0, 0], "scale": [1, 1, 1],
            "dimensions": dict(dims),
            "material": {"color": "#cccccc", "metalness": 0, "roughness": 0.8, "opacity": 1},
            "visible": True}


# ---------------------------------------------------------------------------
# Stub model — deterministic, no Ollama. Labels itself clearly.
# ---------------------------------------------------------------------------

# Room size per prompt (width x depth, meters). p2 needs a wider room:
# four 1.6 m desks cannot fit in one 6 m row with clearance.
ROOM_DIMS: dict[str, tuple[float, float]] = {"p2-office": (8, 6)}


def stub_scene_for(prompt_id: str, catalog: dict[str, dict]) -> dict:
    """A canned, by-construction-valid scene per prompt (room + catalog
    assets placed with real catalog dimensions and >= 0.1 m clearance, so
    validate_layout reports VALID). This is a harness smoke test, NOT a
    model result. Positions were checked against the catalog dimensions
    (sofa 2.0x0.9, coffee-table 1.2x0.6, television 1.25x0.08, plant
    0.5x0.5, office-desk 1.6x0.8, office-chair 0.6x0.6, bookshelf 1.0x0.35,
    floor-lamp 0.4x0.4) and the room's inner faces (walls 0.15 thick)."""
    width, depth = ROOM_DIMS.get(prompt_id, (6, 5))
    objs = room_objects(width, depth)
    by_id = catalog
    y = lambda asset_id: by_id[asset_id]["dimensions"]["height"] / 2
    if prompt_id == "p1-living-room":
        objs += [
            asset_object(by_id["sofa"], "Sofa", [-1.75, y("sofa"), -1.8]),
            asset_object(by_id["coffee-table"], "Coffee Table", [-0.15, y("coffee-table"), -1.95]),
            asset_object(by_id["television"], "Television", [1.125, y("television"), -2.21]),
            # Plants on the south side: the north side is full (sofa spans
            # x -2.75..-0.75 at z -2.25..-1.35, so a plant at (-2.5, -2.0)
            # would collide with it).
            asset_object(by_id["indoor-plant"], "Plant 1", [-2.5, y("indoor-plant"), 1.5]),
            asset_object(by_id["indoor-plant"], "Plant 2", [2.5, y("indoor-plant"), 1.5]),
        ]
    elif prompt_id == "p2-office":
        # 8 m room: desks 1.6 wide at 1.8 m spacing (0.2 m gaps), chairs
        # 1.2 m in front of their desks, bookshelf clear of the east wall
        # (inner face x 3.925; bookshelf spans 2.8..3.8).
        for i, x in enumerate([-2.7, -0.9, 0.9, 2.7]):
            objs.append(asset_object(by_id["office-desk"], f"Desk {i + 1}", [x, y("office-desk"), -1.5]))
            objs.append(asset_object(by_id["office-chair"], f"Chair {i + 1}", [x, y("office-chair"), -0.3]))
        objs.append(asset_object(by_id["bookshelf"], "Bookshelf", [3.3, y("bookshelf"), 2.0]))
    elif prompt_id == "p4-fix-overlap":
        # Two sofas deliberately apart after "correction" — the stub models
        # the corrected end state; the colliding start state is built by
        # setup_scene_for() below and corrected via update_object.
        objs += [asset_object(by_id["sofa"], "Sofa One", [-1.75, y("sofa"), -1.8]),
                 asset_object(by_id["sofa"], "Sofa Two", [1.0, y("sofa"), -1.8])]
    elif prompt_id == "p5-floor-lamps":
        # Full p1 living room plus two lamps near the sofa (approach A
        # PUTs this whole end state; approach B diffs it against the p1
        # setup scene and adds only the lamps).
        objs += [asset_object(by_id["sofa"], "Sofa", [-1.75, y("sofa"), -1.8]),
                 asset_object(by_id["coffee-table"], "Coffee Table", [-0.15, y("coffee-table"), -1.95]),
                 asset_object(by_id["television"], "Television", [1.125, y("television"), -2.21]),
                 asset_object(by_id["indoor-plant"], "Plant 1", [-2.5, y("indoor-plant"), 1.5]),
                 asset_object(by_id["indoor-plant"], "Plant 2", [2.5, y("indoor-plant"), 1.5]),
                 asset_object(by_id["floor-lamp"], "Floor Lamp 1", [-2.5, y("floor-lamp"), -1.0]),
                 asset_object(by_id["floor-lamp"], "Floor Lamp 2", [-0.5, y("floor-lamp"), -1.0])]
    else:  # p3-move-sofa: sofa moved toward the TV and dark blue; the
        # coffee table moves south so it does not collide with the sofa's
        # new position (sofa z -1.95..-1.05 vs table z -2.25..-1.65).
        sofa = asset_object(by_id["sofa"], "Sofa", [-0.3, y("sofa"), -1.5])
        sofa["material"]["color"] = "#1a2a6c"  # dark blue
        objs += [sofa,
                 asset_object(by_id["coffee-table"], "Coffee Table", [0.0, y("coffee-table"), -0.5]),
                 asset_object(by_id["television"], "Television", [1.125, y("television"), -2.21]),
                 asset_object(by_id["indoor-plant"], "Plant 1", [-2.5, y("indoor-plant"), 1.5]),
                 asset_object(by_id["indoor-plant"], "Plant 2", [2.5, y("indoor-plant"), 1.5])]
    doc = new_scene_document(f"stub-{prompt_id}", objs)
    if prompt_id == "p1-living-room":
        doc["lighting"] = {"ambient": {"color": "#ffd9a0", "intensity": 0.9},
                           "directional": {"color": "#fff2dd", "position": [5, 8, 5],
                                           "intensity": 1.0, "castShadow": True}}
    return doc


def setup_scene_for(prompt: dict, backend: Backend, catalog: dict[str, dict]) -> tuple[str, str]:
    """Build the starting scene a prompt needs. Fresh prompts get an empty
    scene; p3/p5 start from the p1 living room; p4 starts colliding."""
    pid = prompt["id"]
    project_id, scene_id = backend.create_project_and_scene(f"eval-{pid}")
    if pid in ("p3-move-sofa", "p5-floor-lamps"):
        doc = stub_scene_for("p1-living-room", catalog)
        status, _ = backend.put_scene(project_id, scene_id, doc, 0)
        if status != 200:
            raise RuntimeError(f"setup PUT failed: HTTP {status}")
    elif pid == "p4-fix-overlap":
        doc = new_scene_document(f"eval-{pid}", room_objects(6, 5))
        sofas = [asset_object(catalog["sofa"], "Sofa One", [0, 0.425, 0]),
                 asset_object(catalog["sofa"], "Sofa Two", [0, 0.425, 0])]
        doc["objects"] += sofas
        status, _ = backend.put_scene(project_id, scene_id, doc, 0)
        if status != 200:
            raise RuntimeError(f"setup PUT failed: HTTP {status}")
    return project_id, scene_id


# ---------------------------------------------------------------------------
# Approach runners — live and stub share the metric code below
# ---------------------------------------------------------------------------

def run_approach_a_live(prompt: dict, backend: Backend, ollama: Ollama,
                        catalog_ids: set[str]) -> dict:
    row = empty_row(prompt, "A-direct-json", ollama.model)
    project_id = scene_id = None
    started = time.monotonic()
    try:
        project_id, scene_id = backend.create_project_and_scene(f"eval-a-{prompt['id']}")
        catalog_text = "\n".join(
            f"- {a['id']}: {a['name']} ({a['dimensions']})" for a in backend.catalog())
        reply = ollama.chat_once(
            DIRECT_JSON_SYSTEM_PROMPT + "\nCatalog assets (id: name, dimensions in meters):\n" + catalog_text,
            prompt["prompt"])
        document = parse_scene_json(reply)
        document["name"] = f"eval-a-{prompt['id']}"
        status, _ = backend.put_scene(project_id, scene_id, document, 0)
        if status != 200:
            row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                       error=f"PUT scene failed: HTTP {status}")
            return row
        scene = backend.get_scene(scene_id)
        validation = backend.validate(scene_id)
        counts = count_issue_types(validation)
        row.update(status="COMPLETED" if validation.get("status") == "VALID" else "PARTIALLY_COMPLETED",
                   created_objects=len(scene_document(scene).get("objects", [])),
                   invalid_asset_refs=invalid_asset_refs(scene, catalog_ids),
                   success=1 if validation.get("status") == "VALID" else 0,
                   duration_ms=int((time.monotonic() - started) * 1000),
                   final_validation=validation.get("status", ""), **counts)
    except Exception as e:
        row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                   error=str(e)[:500])
    finally:
        if project_id:
            backend.delete_project(project_id)
    return row


def run_approach_a_stub(prompt: dict, backend: Backend,
                        catalog: dict[str, dict]) -> dict:
    row = empty_row(prompt, "A-direct-json", "stub (no live model)")
    project_id = scene_id = None
    started = time.monotonic()
    try:
        project_id, scene_id = setup_scene_for(prompt, backend, catalog)
        document = stub_scene_for(prompt["id"], catalog)
        # p3/p5/p4 are edits: PUT the stub's end state over the setup scene.
        current = backend.get_scene(scene_id)
        status, _ = backend.put_scene(project_id, scene_id, document, current["revision"])
        if status != 200:
            row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                       error=f"PUT scene failed: HTTP {status}")
            return row
        scene = backend.get_scene(scene_id)
        validation = backend.validate(scene_id)
        counts = count_issue_types(validation)
        row.update(status="COMPLETED" if validation.get("status") == "VALID" else "PARTIALLY_COMPLETED",
                   created_objects=len(scene_document(scene).get("objects", [])),
                   invalid_asset_refs=invalid_asset_refs(scene, set(catalog)),
                   success=1 if validation.get("status") == "VALID" else 0,
                   duration_ms=int((time.monotonic() - started) * 1000),
                   final_validation=validation.get("status", ""), **counts)
    except Exception as e:
        row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                   error=str(e)[:500])
    finally:
        if project_id:
            backend.delete_project(project_id)
    return row


def run_approach_b_live(prompt: dict, backend: Backend, ollama: Ollama) -> dict:
    row = empty_row(prompt, "B-mcp-agentic", ollama.model)
    project_id = scene_id = None
    started = time.monotonic()
    try:
        project_id, scene_id = backend.create_project_and_scene(f"eval-b-{prompt['id']}")
        run = backend.start_agent_run(scene_id, prompt["prompt"])
        run_id = run["id"]
        deadline = time.monotonic() + RUN_POLL_TIMEOUT_MS / 1000
        final = run
        while time.monotonic() < deadline:
            final = backend.get_run(run_id)
            if final.get("status") in ("COMPLETED", "FAILED", "CANCELLED", "PARTIALLY_COMPLETED"):
                break
            time.sleep(RUN_POLL_INTERVAL_S)
        tools = backend.get_run_tools(run_id)
        validation = backend.validate(scene_id)
        counts = count_issue_types(validation)
        corrections = sum(1 for t in tools if t.get("toolName") == "validate_layout")
        row.update(status=final.get("status", "UNKNOWN"),
                   tool_calls=final.get("toolCallCount", len(tools)),
                   corrections=max(0, corrections - 1),  # first validate is not a correction
                   duration_ms=final.get("durationMs") or int((time.monotonic() - started) * 1000),
                   success=1 if final.get("status") == "COMPLETED" else 0,
                   final_validation=validation.get("status", ""),
                   error=(final.get("error") or "")[:500], **counts)
        scene = backend.get_scene(scene_id)
        row["created_objects"] = len(scene_document(scene).get("objects", []))
    except Exception as e:
        row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                   error=str(e)[:500])
    finally:
        if project_id:
            backend.delete_project(project_id)
    return row


def run_approach_b_stub(prompt: dict, backend: Backend,
                        catalog: dict[str, dict]) -> dict:
    """Scripted MCP tool sequence over the real /mcp endpoint — the same
    tools, order and revision discipline the orchestrator uses, minus the
    model. Tool-call and correction counts are the scripted sequence's."""
    row = empty_row(prompt, "B-mcp-agentic", "stub (no live model)")
    project_id = scene_id = None
    started = time.monotonic()
    tool_calls = 0
    corrections = 0
    try:
        project_id, scene_id = setup_scene_for(prompt, backend, catalog)
        backend.mcp_initialize()
        rev = backend.get_scene(scene_id)["revision"]
        tool_calls += 1  # get_scene_context
        ctx = backend.mcp_tool("get_scene_context", {"sceneId": scene_id})
        if ctx.get("_isError"):
            raise RuntimeError(f"get_scene_context failed: {ctx}")
        rev = ctx.get("revision", rev)
        pid = prompt["id"]
        if pid in ("p1-living-room", "p2-office"):
            # Fresh build: room, then the stub's furniture via add_object.
            room_w, room_d = ROOM_DIMS.get(pid, (6, 5))
            res = backend.mcp_tool("create_room", {"sceneId": scene_id, "width": room_w,
                                                   "depth": room_d, "height": 2.7,
                                                   "wallThickness": 0.15,
                                                   "expectedRevision": rev})
            if res.get("_isError"):
                raise RuntimeError(f"create_room failed: {res}")
            tool_calls += 1
            rev = res["revision"]
            for obj in stub_scene_for(pid, catalog)["objects"]:
                if obj["name"] in ("Floor", "Wall North", "Wall South", "Wall East", "Wall West"):
                    continue
                args: dict = {"sceneId": scene_id, "name": obj["name"],
                              "position": obj["position"], "expectedRevision": rev}
                if obj.get("assetId"):
                    args["assetId"] = obj["assetId"]
                else:
                    args["geometryType"] = obj["type"]
                    args["dimensions"] = obj["dimensions"]
                res = backend.mcp_tool("add_object", args)
                if res.get("_isError"):
                    raise RuntimeError(f"add_object {obj['name']} failed: {res}")
                tool_calls += 1
                rev = res["revision"]
            if pid == "p1-living-room":
                res = backend.mcp_tool("update_lighting", {
                    "sceneId": scene_id,
                    "lighting": {"ambient": {"intensity": 0.9, "color": "#ffd9a0"},
                                 "directional": {"intensity": 1.0, "color": "#fff2dd",
                                                 "position": [5, 8, 5], "castShadow": True}},
                    "expectedRevision": rev})
                if res.get("_isError"):
                    raise RuntimeError(f"update_lighting failed: {res}")
                tool_calls += 1
                rev = res["revision"]
        elif pid == "p4-fix-overlap":
            # Read the collision, move Sofa Two to the suggested position, re-validate.
            res = backend.mcp_tool("validate_layout", {"sceneId": scene_id})
            tool_calls += 1
            if res.get("status") != "INVALID":
                raise RuntimeError(f"expected INVALID setup, got {res.get('status')}")
            suggestion = (res.get("suggestions") or [{}])[0]
            sofa_two = next(o for o in scene_document(backend.get_scene(scene_id))["objects"]
                            if o["name"] == "Sofa Two")
            res = backend.mcp_tool("update_object", {
                "sceneId": scene_id, "objectId": sofa_two["id"],
                "position": suggestion["suggestedPosition"], "expectedRevision": rev})
            if res.get("_isError"):
                raise RuntimeError(f"update_object failed: {res}")
            tool_calls += 1
            corrections += 1
            rev = res["revision"]
        elif pid in ("p3-move-sofa", "p5-floor-lamps"):
            # Edit the p1 setup scene via the tools (no direct PUT): diff
            # the setup scene against the stub's end state by object name —
            # changed objects get update_object, new ones get add_object.
            current = {o["name"]: o for o in
                       scene_document(backend.get_scene(scene_id))["objects"]}
            for obj in stub_scene_for(pid, catalog)["objects"]:
                if obj["name"] in ("Floor", "Wall North", "Wall South", "Wall East", "Wall West"):
                    continue
                cur = current.get(obj["name"])
                if cur is None:
                    args: dict = {"sceneId": scene_id, "name": obj["name"],
                                  "position": obj["position"], "expectedRevision": rev}
                    if obj.get("assetId"):
                        args["assetId"] = obj["assetId"]
                    else:
                        args["geometryType"] = obj["type"]
                        args["dimensions"] = obj["dimensions"]
                    res = backend.mcp_tool("add_object", args)
                    if res.get("_isError"):
                        raise RuntimeError(f"add_object {obj['name']} failed: {res}")
                    tool_calls += 1
                    rev = res["revision"]
                elif (cur["position"] != obj["position"]
                        or cur["material"]["color"] != obj["material"]["color"]):
                    res = backend.mcp_tool("update_object", {
                        "sceneId": scene_id, "objectId": cur["id"],
                        "position": obj["position"],
                        "material": obj["material"]["color"],
                        "expectedRevision": rev})
                    if res.get("_isError"):
                        raise RuntimeError(f"update_object {obj['name']} failed: {res}")
                    tool_calls += 1
                    corrections += 1
                    rev = res["revision"]
        # Orchestrator's own validation round, then save.
        res = backend.mcp_tool("validate_layout", {"sceneId": scene_id})
        tool_calls += 1
        if res.get("_isError"):
            raise RuntimeError(f"validate_layout failed: {res}")
        validation = res
        res = backend.mcp_tool("save_scene", {"sceneId": scene_id,
                                              "description": f"eval stub {pid}",
                                              "expectedRevision": rev})
        tool_calls += 1
        if res.get("_isError"):
            raise RuntimeError(f"save_scene failed: {res}")
        scene = backend.get_scene(scene_id)
        counts = count_issue_types(validation)
        row.update(status="COMPLETED" if validation.get("status") == "VALID" else "PARTIALLY_COMPLETED",
                   created_objects=len(scene_document(scene).get("objects", [])),
                   success=1 if validation.get("status") == "VALID" else 0,
                   duration_ms=int((time.monotonic() - started) * 1000),
                   tool_calls=tool_calls, corrections=corrections,
                   final_validation=validation.get("status", ""), **counts)
    except Exception as e:
        row.update(status="FAILED", duration_ms=int((time.monotonic() - started) * 1000),
                   tool_calls=tool_calls, corrections=corrections,
                   error=str(e)[:500])
    finally:
        if project_id:
            backend.delete_project(project_id)
    return row


def dry_run_fixtures() -> list[dict]:
    """Canned data exercising every metric bucket with no network."""
    valid = {"status": "VALID", "issues": []}
    invalid = {"status": "INVALID", "issues": [
        {"type": "COLLISION", "message": "Objects 'Sofa One' and 'Sofa Two' intersect by 0.850 m."},
        {"type": "OUT_OF_BOUNDS", "message": "Object 'Television' is out of bounds."},
        {"type": "UNSUPPORTED_PLACEMENT", "message": "Object 'Plant' is floating."},
        {"type": "PARTIAL_SUPPORT", "message": "Object 'Lamp' is partially supported."}]}
    rows = []
    for prompt in load_prompts():
        for approach in ("A-direct-json", "B-mcp-agentic"):
            row = empty_row(prompt, approach, "dry-run")
            validation = valid if approach == "B-mcp-agentic" else invalid
            counts = count_issue_types(validation)
            row.update(status="COMPLETED" if validation["status"] == "VALID" else "PARTIALLY_COMPLETED",
                       created_objects=12 if approach == "B-mcp-agentic" else 10,
                       invalid_asset_refs=0, success=1 if validation["status"] == "VALID" else 0,
                       duration_ms=1234, tool_calls=9 if approach == "B-mcp-agentic" else 0,
                       corrections=1 if approach == "B-mcp-agentic" else 0,
                       final_validation=validation["status"], **counts)
            rows.append(row)
    return rows


# ---------------------------------------------------------------------------
# Driver
# ---------------------------------------------------------------------------

def load_prompts() -> list[dict]:
    with open(PROMPTS_FILE, encoding="utf-8") as f:
        return json.load(f)["prompts"]


def write_outputs(rows: list[dict], out_base: Path) -> tuple[Path, Path]:
    out_base.parent.mkdir(parents=True, exist_ok=True)
    csv_path = out_base.with_suffix(".csv")
    json_path = out_base.with_suffix(".json")
    with open(csv_path, "w", newline="", encoding="utf-8") as f:
        writer = csv.DictWriter(f, fieldnames=CSV_COLUMNS)
        writer.writeheader()
        for row in rows:
            writer.writerow({c: row.get(c, "") for c in CSV_COLUMNS})
    with open(json_path, "w", encoding="utf-8") as f:
        json.dump({"generated_at": datetime.now(timezone.utc).isoformat(),
                   "columns": CSV_COLUMNS, "rows": rows}, f, indent=2)
    return csv_path, json_path


def main(argv: list[str] | None = None) -> int:
    parser = argparse.ArgumentParser(description="SceneMind A-vs-B research evaluation harness")
    parser.add_argument("--mode", choices=["live", "stub", "dry-run"], default="dry-run")
    parser.add_argument("--base-url", default="http://[::1]:8080",
                        help="Backend base URL (default http://[::1]:8080; use http://localhost:8080 on the Mac)")
    parser.add_argument("--ollama-url", default="http://localhost:11434")
    parser.add_argument("--model", default="qwen2.5:7b")
    parser.add_argument("--out", default=None,
                        help="Output base path without extension (default benchmarks/results/<utc-timestamp>)")
    parser.add_argument("--prompts", default=None, help="Prompt ids to run, comma-separated (default: all)")
    args = parser.parse_args(argv)

    prompts = load_prompts()
    if args.prompts:
        wanted = set(args.prompts.split(","))
        prompts = [p for p in prompts if p["id"] in wanted]
        if not prompts:
            print(f"no prompts match: {args.prompts}", file=sys.stderr)
            return 2

    stamp = datetime.now(timezone.utc).strftime("%Y%m%dT%H%M%SZ")
    out_base = Path(args.out) if args.out else (RESULTS_DIR / f"eval-{args.mode}-{stamp}")

    if args.mode == "dry-run":
        rows = dry_run_fixtures()
        rows = [r for r in rows if r["prompt_id"] in {p["id"] for p in prompts}]
        csv_path, json_path = write_outputs(rows, out_base)
        print(f"dry-run: wrote {len(rows)} rows to {csv_path} and {json_path}")
        return 0

    backend = Backend(args.base_url)
    try:
        backend.login()
    except Exception as e:
        print(f"backend login failed ({args.base_url}): {e}", file=sys.stderr)
        print("Start the backend first: cd backend && ./mvnw spring-boot:run", file=sys.stderr)
        return 2
    catalog_list = backend.catalog()
    catalog = {a["id"]: a for a in catalog_list}
    catalog_ids = set(catalog)

    if args.mode == "live":
        ollama = Ollama(args.ollama_url, args.model)
        ok, reason = ollama.reachable()
        if not ok:
            # Honest PENDING: no model, no numbers. Never fabricate.
            rows = []
            for prompt in prompts:
                for approach in ("A-direct-json", "B-mcp-agentic"):
                    row = empty_row(prompt, approach, args.model)
                    row["error"] = f"PENDING — Ollama unreachable at {args.ollama_url}: {reason}. Start it (ollama serve) and pull the model (ollama pull {args.model}), then re-run."
                    rows.append(row)
            csv_path, json_path = write_outputs(rows, out_base)
            print(f"live: Ollama unreachable ({reason}); wrote {len(rows)} PENDING rows to {csv_path}")
            return 2
        if not ollama.has_model():
            print(f"WARNING: model {args.model} not in Ollama's list at {args.ollama_url} — continuing anyway; Ollama will report the error per call.",
                  file=sys.stderr)
        rows = []
        for prompt in prompts:
            print(f"live A {prompt['id']} ...", flush=True)
            rows.append(run_approach_a_live(prompt, backend, ollama, catalog_ids))
            print(f"live B {prompt['id']} ...", flush=True)
            rows.append(run_approach_b_live(prompt, backend, ollama))
        csv_path, json_path = write_outputs(rows, out_base)
        print(f"live: wrote {len(rows)} rows to {csv_path} and {json_path}")
        return 0

    # stub mode
    rows = []
    for prompt in prompts:
        print(f"stub A {prompt['id']} ...", flush=True)
        rows.append(run_approach_a_stub(prompt, backend, catalog))
        print(f"stub B {prompt['id']} ...", flush=True)
        rows.append(run_approach_b_stub(prompt, backend, catalog))
    csv_path, json_path = write_outputs(rows, out_base)
    print(f"stub: wrote {len(rows)} rows to {csv_path} and {json_path}")
    print("NOTE: stub rows are harness smoke-test results (model='stub (no live model)'), not model results.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())

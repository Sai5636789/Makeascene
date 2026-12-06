# MCP tools — SceneMind AI

The backend serves a genuine MCP server over **Streamable HTTP** at
`POST/GET/DELETE /mcp` (see `architecture.md` for the topology). This page
documents the 9 tools, their input schemas (copied verbatim from a live
`tools/list` response), and example requests/responses (copied from a live
session — see "Live transcript" below).

## Endpoint and auth

- **Transport:** MCP Streamable HTTP, endpoint `/mcp`. `initialize`
  returns plain JSON; `tools/list` and `tools/call` return SSE
  (`event: message`, `data: <jsonrpc>`) or plain JSON — a client must
  accept both. The server issues an `mcp-session-id` response header on
  `initialize`; send it back as the `Mcp-Session-Id` request header.
- **Auth:** the same JWT as the REST API (`Authorization: Bearer <jwt>`).
  Unauthenticated `POST /mcp` → **403** before any tool is reachable.
  Tools take **no `userId` parameter** and never trust model-supplied
  identity: the owner of every mutation is the authenticated user of the
  HTTP request, captured into the MCP transport context.
- **Results:** every tool returns one JSON object as text content
  (`isError: false`). Errors return `isError: true` with a JSON error
  object as the text content — see "Errors".
- **Listing:** `GET /api/v1/mcp/tools` (JWT required) lists the same 9
  tools from the server's live tool registry — never a hardcoded list.

## Errors

```json
{"error": {"code": "STALE_REVISION", "message": "Stale revision: the scene has moved on; re-read it with get_scene_context and retry with the current revision", "status": 409, "currentRevision": 4}}
```

| `code` | `status` | Meaning |
|---|---|---|
| `STALE_REVISION` | 409 | `expectedRevision` is not the stored revision; `currentRevision` is the stored one. Re-read with `get_scene_context` and retry. Mirrors the REST 409. |
| `INVALID_ARGUMENT` | 400 | Validated schema/argument error (bad UUID, missing required argument, negative dimension, unknown `assetId`, both/neither of `assetId`/`geometryType`, …). Never a silent default. |
| `NOT_FOUND` | 404 | Scene or object not found — including scenes owned by another user (owner checks are enforced in the domain service). |
| `UNAUTHENTICATED` | 401 | No authenticated user in the MCP execution context. |
| `INTERNAL_ERROR` | 500 | Unexpected tool failure. |

All 9 tools delegate to the same `SceneDomainService` the REST
controllers use — no duplicated business logic. Every mutation takes
`expectedRevision`, runs in one transaction, bumps the revision
server-side, and writes a `scene_versions` row.

## 1. `get_scene_context`

Read the current context of a scene: revision, room dimensions, all
existing objects with their ids and transformations, lighting and scene
constraints. Use before planning any edit.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"}
  },
  "required": ["sceneId"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722"}
```

Example response (fresh scene, no room built yet):

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "name": "MCP Live Scene 2", "revision": 0, "schemaVersion": 1, "units": "meters", "room": {"width": null, "depth": null, "height": null, "wallThickness": null}, "objects": [], "objectCount": 0, "lighting": {"ambient": {"color": "#ffffff", "intensity": 0.6}, "directional": {"color": "#ffffff", "position": [5, 8, 5], "intensity": 1.2, "castShadow": true}}, "environment": {"gridSize": 20, "gridVisible": true, "backgroundColor": "#1a1d21"}, "constraints": "Units are meters; rotations are radians; object pivots are the geometric center of the bounding box; every mutation needs the current revision as expectedRevision."}
```

## 2. `search_assets`

Search the real procedural asset catalog (the same 15 assets
`GET /api/v1/assets` serves) by free text and/or category. Returns
matching asset ids, names, dimensions, categories and descriptions.
Use the returned asset id with `add_object`.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "query": {"type": "string", "description": "Free-text query matched against asset name, description and tags; omit for all assets"},
    "category": {"type": "string", "description": "Category filter, e.g. Living, Bedroom, Architecture; omit for all categories"},
    "maximumResults": {"type": "integer", "format": "int32", "description": "Maximum results, 1..50; default 10"}
  },
  "required": [],
  "additionalProperties": false
}
```

Example request: `{"query": "sofa"}`

Example response:

```json
{"assets": [{"id": "sofa", "name": "Sofa", "category": "Living", "description": "Three-seat sofa with fabric upholstery.", "tags": ["seating", "living-room", "fabric", "three-seat"], "dimensions": {"width": 2.0, "height": 0.85, "depth": 0.9}, "thumbnail": "procedural:sofa", "license": "Procedural (SceneMind, CC0)"}], "count": 1, "totalMatches": 1}
```

## 3. `create_room`

Build (or rebuild) a room as plain scene objects: a floor plane plus four
walls, optionally a ceiling. Any previous room objects (Floor, Wall *,
Ceiling) are replaced in the same revision bump.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "width": {"type": "number", "format": "double", "description": "Room width in meters, > 0"},
    "depth": {"type": "number", "format": "double", "description": "Room depth in meters, > 0"},
    "height": {"type": "number", "format": "double", "description": "Room height in meters, > 0"},
    "wallThickness": {"type": "number", "format": "double", "description": "Wall thickness in meters, > 0 and less than half the smaller floor side"},
    "floorMaterial": {"type": "string", "description": "Floor material as a #rrggbb hex color; omit for the default"},
    "wallMaterial": {"type": "string", "description": "Wall material as a #rrggbb hex color; omit for the default"},
    "ceiling": {"type": "boolean", "description": "Add a ceiling plane; default false"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "width", "depth", "height", "wallThickness", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "width": 6, "depth": 5, "height": 3, "wallThickness": 0.2, "expectedRevision": 0}
```

Example response (5 objects: floor + 4 walls, no ceiling):

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 1, "room": {"width": 6.0, "depth": 5.0, "height": 3.0, "wallThickness": 0.2, "ceiling": false}, "objects": [{"id": "1b35d034-1dd0-4705-9cca-7123a0b23d17", "name": "Floor"}, {"id": "0f65e261-41ee-43b9-928a-b5da2615cb1c", "name": "Wall North"}, {"id": "904d0db0-e98d-44b7-8bde-e2b705147a03", "name": "Wall South"}, {"id": "84b65433-231d-46c0-bd78-e3121af5b507", "name": "Wall East"}, {"id": "7a8dbe72-f8a4-46ae-8d15-0230ed2605d5", "name": "Wall West"}], "objectIds": ["1b35d034-1dd0-4705-9cca-7123a0b23d17", "0f65e261-41ee-43b9-928a-b5da2615cb1c", "904d0db0-e98d-44b7-8bde-e2b705147a03", "84b65433-231d-46c0-bd78-e3121af5b507", "7a8dbe72-f8a4-46ae-8d15-0230ed2605d5"]}
```

## 4. `add_object`

Add one object: either a catalog asset (`assetId`) or a procedural
geometry (`geometryType` plus `dimensions`). Exactly one of `assetId`
and `geometryType` is required. Asset objects get their dimensions from
the catalog; geometry objects need `dimensions`
(e.g. `{"width": 2, "height": 1, "depth": 0.5}` for a box,
`{"radius": 0.5}` for a sphere).

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "assetId": {"type": "string", "description": "Catalog asset id from search_assets; exactly one of assetId and geometryType is required"},
    "geometryType": {"type": "string", "description": "Procedural geometry: box, sphere, cylinder, plane or cone; exactly one of assetId and geometryType is required"},
    "name": {"type": "string", "description": "Object name, 1..200 characters"},
    "position": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "Position [x, y, z] in meters (pivot = bounding-box center)"},
    "rotation": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "Rotation [rx, ry, rz] in radians; default [0, 0, 0]"},
    "scale": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "Scale [sx, sy, sz], each > 0; default [1, 1, 1]"},
    "dimensions": {"type": "object", "description": "Dimensions object, e.g. {\"width\": 2, \"height\": 1, \"depth\": 0.5} for a box or {\"radius\": 0.5} for a sphere; required for geometry objects, ignored for assets (catalog dimensions apply)"},
    "material": {"type": "string", "description": "Material color as a #rrggbb hex string; default #cccccc"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "name", "position", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "assetId": "sofa", "name": "Sofa", "position": [0, 0.425, 0], "expectedRevision": 1}
```

Example response:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 2, "objectId": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "object": {"name": "Sofa", "type": "asset", "assetId": "sofa", "position": [0.0, 0.425, 0.0], "rotation": [0.0, 0.0, 0.0], "scale": [1.0, 1.0, 1.0], "id": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "visible": true, "material": {"color": "#cccccc", "metalness": 0, "roughness": 0.8, "opacity": 1}, "dimensions": {"width": 2.0, "height": 0.85, "depth": 0.9}}, "appliedTransformation": {"position": [0.0, 0.425, 0.0], "rotation": [0.0, 0.0, 0.0], "scale": [1.0, 1.0, 1.0]}, "dimensions": {"width": 2.0, "height": 0.85, "depth": 0.9}}
```

## 5. `update_object`

Update one object. Only the supplied properties change; every
unspecified property is preserved (including `material` and `assetId`).

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "objectId": {"type": "string", "description": "UUID of the object"},
    "position": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "New position [x, y, z] in meters; omit to keep"},
    "rotation": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "New rotation [rx, ry, rz] in radians; omit to keep"},
    "scale": {"type": "array", "items": {"type": "number", "format": "double"}, "description": "New scale [sx, sy, sz], each > 0; omit to keep"},
    "material": {"type": "string", "description": "New material color as a #rrggbb hex string; omit to keep"},
    "visible": {"type": "boolean", "description": "New visibility; omit to keep"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "objectId", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "objectId": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "position": [1, 0.425, -1], "expectedRevision": 2}
```

Example response:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 3, "objectId": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "object": {"id": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "name": "Sofa", "type": "asset", "scale": [1.0, 1.0, 1.0], "assetId": "sofa", "visible": true, "material": {"color": "#cccccc", "opacity": 1, "metalness": 0, "roughness": 0.8}, "position": [1.0, 0.425, -1.0], "rotation": [0.0, 0.0, 0.0], "dimensions": {"depth": 0.9, "width": 2.0, "height": 0.85}}}
```

## 6. `remove_object`

Remove one object from a scene.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "objectId": {"type": "string", "description": "UUID of the object"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "objectId", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "objectId": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb", "expectedRevision": 3}
```

Example response (illustrative — same shape as the behavior covered by
`McpServerToolsTest.removeObjectHappyPathAndErrors`, which asserts
revision 3 and the removed id):

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 4, "removedObjectId": "a7caa67b-a50a-4b45-8cd2-03f3e54454fb"}
```

## 7. `validate_layout`

Validate a scene's spatial layout: furniture collisions, objects out of
bounds, invalid transformations and unsupported (floating) placements.
Returns a `VALID` / `WARNING` / `INVALID` status, the issues with
suggested corrections, and free positions for objects that need moving.
This folds in the former `scene.validate` tool: the stored document is
always schema-valid by construction, and schema validity is re-checked
here too (`schemaValid`).

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"}
  },
  "required": ["sceneId"],
  "additionalProperties": false
}
```

Example request: `{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722"}`

Example response (valid layout):

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 3, "status": "VALID", "valid": true, "schemaValid": true, "issues": [], "suggestions": [], "collisionPairs": [], "outOfBoundsObjectIds": [], "invalidTransformationObjectIds": [], "unsupportedPlacementObjectIds": []}
```

Example response (two sofas at the same spot — shape from
`McpServerToolsTest.validateLayoutDetectsCollision`, which asserts status
`INVALID`, exactly 1 collision pair and a non-empty suggestion; ids and
coordinates elided):

```json
{"sceneId": "…", "revision": 3, "status": "INVALID", "valid": false, "schemaValid": true, "issues": [{"type": "COLLISION", "severity": "ERROR", "objectIds": ["…", "…"], "message": "Objects 'Sofa One' and 'Sofa Two' intersect by … m.", "suggestedCorrection": "Move 'Sofa Two' to […]."}], "suggestions": [{"objectId": "…", "suggestedPosition": […], "reason": "Free position for 'Sofa Two' without collision."}], "collisionPairs": ["… <-> …"], "outOfBoundsObjectIds": [], "invalidTransformationObjectIds": [], "unsupportedPlacementObjectIds": []}
```

## 8. `save_scene`

Save a checkpoint of the current scene state: writes a new
`scene_versions` row and bumps the revision server-side. Returns the
checkpoint id, the new scene revision and the timestamp.

The `description` is validated (max 500 characters), returned in the
response and written to the call log — it is **not** persisted on the
version row: `scene_versions` has no description column by design, and
the scene contract is unchanged.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "description": {"type": "string", "description": "Human-readable checkpoint description (max 500 characters); recorded in the call log, not stored on the version row"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "description": "Live curl check", "expectedRevision": 3}
```

Example response:

```json
{"checkpointId": "5d8f6194-0be5-4981-a038-f4aa75f826dc", "sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 4, "description": "Live curl check", "createdAt": "2026-11-30T06:51:53.523220693Z"}
```

## 9. `update_lighting`

Update a scene's lighting: ambient and/or directional light (intensity,
color, position, shadows). Only the supplied lighting fields change;
every unspecified field is preserved (merged over the stored lighting
block by `SceneDomainService.updateLighting`), and the whole document is
re-validated against the scene schema. This is the tool the agent uses
for "warm lighting" — e.g. ambient `#ffd9a0` at 0.9 with a warm
directional `#fff2dd`.

Input schema:

```json
{
  "$schema": "https://json-schema.org/draft/2020-12/schema",
  "type": "object",
  "properties": {
    "sceneId": {"type": "string", "description": "UUID of the scene"},
    "lighting": {"type": "object", "description": "Lighting object, e.g. {\"ambient\": {\"intensity\": 0.9, \"color\": \"#ffd9a0\"}, \"directional\": {\"intensity\": 1.0, \"color\": \"#fff2dd\", \"position\": [5, 8, 5], \"castShadow\": true}}; at least one of ambient/directional is required"},
    "expectedRevision": {"type": "integer", "format": "int32", "description": "Current scene revision; stale values are rejected"}
  },
  "required": ["sceneId", "lighting", "expectedRevision"],
  "additionalProperties": false
}
```

Example request:

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "lighting": {"ambient": {"intensity": 0.9, "color": "#ffd9a0"}, "directional": {"intensity": 1.0, "color": "#fff2dd", "position": [5, 8, 5], "castShadow": true}}, "expectedRevision": 0}
```

Example response (shape verified by
`McpServerToolsTest.updateLightingHappyPathAndErrors`, which asserts
revision 1, the warm ambient values, and that a partial ambient-only
update preserves the directional light):

```json
{"sceneId": "452d77a0-0210-4672-8d8a-f35f07cf0722", "revision": 1, "lighting": {"ambient": {"color": "#ffd9a0", "intensity": 0.9}, "directional": {"color": "#fff2dd", "position": [5.0, 8.0, 5.0], "intensity": 1.0, "castShadow": true}}}
```

Unknown lighting keys (`spot`, …), an empty `lighting` object, and stale
revisions are rejected with `INVALID_ARGUMENT` / `STALE_REVISION` like
the other mutation tools.

## Live transcript

Raw JSON-RPC over Streamable HTTP against the backend on `:8081`
(demo user, scratch scene `452d77a0-0210-4672-8d8a-f35f07cf0722`,
scratch project deleted afterwards), 2026-11-30:

```
POST /mcp  {"jsonrpc":"2.0","id":1,"method":"initialize","params":{"protocolVersion":"2025-03-26","capabilities":{},"clientInfo":{"name":"curl-check","version":"0.1"}}}
  → 200 application/json {"jsonrpc":"2.0","id":1,"result":{"protocolVersion":"2025-03-26","capabilities":{"logging":{},"tools":{"listChanged":true}},"serverInfo":{"name":"scenemind-mcp-server","version":"0.1.0"}}}
  → header mcp-session-id: fa7a9747-7a62-4986-9c1a-ce4209ec07fd

POST /mcp  {"jsonrpc":"2.0","method":"notifications/initialized"}  → 202
POST /mcp  {"jsonrpc":"2.0","id":2,"method":"tools/list","params":{}}
  → event:message data:{"jsonrpc":"2.0","id":2,"result":{"tools":[{...9 tools now; 8 at the time of this transcript, before update_lighting was added...}]}}
  → tools: ['remove_object', 'update_object', 'add_object', 'create_room', 'get_scene_context', 'search_assets', 'validate_layout', 'save_scene']

tools/call get_scene_context   → revision 0, objects []          (isError=false)
tools/call create_room         → revision 1, 5 objectIds         (isError=false)
tools/call search_assets       → sofa, 2.0×0.85×0.9, Living       (isError=false)
tools/call add_object          → revision 2, sofa dimensions set (isError=false)
tools/call update_object       → revision 3, position [1,0.425,-1] (isError=false)
tools/call validate_layout     → status VALID                     (isError=false)
tools/call save_scene          → revision 4, checkpointId 5d8f6194-… (isError=false)
tools/call create_room (rev 0) → isError=true {"error":{"code":"STALE_REVISION","message":"Stale revision: the scene has moved on; re-read it with get_scene_context and retry with the current revision","status":409,"currentRevision":4}}

GET /api/v1/scenes/452d77a0-0210-4672-8d8a-f35f07cf0722
  → revision 4, objects: 6 [Floor, Wall North, Wall South, Wall East, Wall West, Sofa]
```

Unauthenticated `POST /mcp` (no `Authorization` header) → **403**.

## Testing

```bash
cd backend
./mvnw test                                  # full suite (112 tests, 2026-11-30)
./mvnw -Dtest=McpVerificationClientTest test # the 10-step verification sequence alone
```

`McpVerificationClientTest` runs the exact sequence above (connect →
discover → context → room → search sofa → add → update → validate →
save → REST GET confirms room + sofa + revision) against the real
server over the real protocol, asserting on real tool results.
`McpServerToolsTest` covers each tool's happy path, stale-revision
error and invalid-argument error, plus cross-owner rejection.
`McpClientListsToolsTest` proves tool discovery and unauthenticated
rejection. (Run with `JAVA_HOME=/home/hatch/.local/jdk21` in this VM.)

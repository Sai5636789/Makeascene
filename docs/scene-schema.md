# Scene schema

Authoritative contract: `shared-contracts/scene-schema.json`
(JSON Schema draft-07; mirrored in `backend/src/main/resources/scene-schema.json`
and `mcp-server/src/main/resources/scene-schema.json`). The TypeScript mirror is
`shared-contracts/scene-schema.ts`. Do not change the wire format without
changing all three together.

## Units and coordinate system

- **Units: meters.** All positions, dimensions, and distances are in meters.
- **Coordinate system: right-handed, Y-up.** +Y is up, +Z toward the viewer
  in the default camera view.
- **Rotations: radians**, Euler angles in XYZ order, applied about the pivot.
- **Pivot: the geometric center of the object** (center of its bounding box).
  `position` is the pivot in world space; rotation and scale are applied
  about the pivot. Example: a box of height 0.75 standing on the floor has
  its pivot at y = 0.375, not y = 0.
- **Colors:** `#rrggbb` hex strings.
- **Material factors** (`metalness`, `roughness`, `opacity`): 0..1.

## Top-level fields

| Field | Type | Notes |
|---|---|---|
| `sceneId` | UUID string | Must match the scene id in the URL on save |
| `schemaVersion` | integer, const `1` | Bump only with a coordinated contract change |
| `revision` | integer, >= 0 | Starts at **0** on creation; +1 server-side on every save |
| `name` | string, 1..200 | Scene display name |
| `units` | string, const `"meters"` | |
| `objects` | array | Scene objects (below) |
| `lighting` | object | `ambient` {intensity >= 0, color}, `directional` {intensity >= 0, color, position [x,y,z], castShadow} |
| `environment` | object | `backgroundColor` (#rrggbb), `gridVisible` (bool), `gridSize` (number > 0) |

## Objects

| Field | Type | Notes |
|---|---|---|
| `id` | UUID string | Stable across saves; used for selection/sync |
| `name` | string, 1..200 | Display name |
| `type` | enum | `box`, `sphere`, `cylinder`, `plane`, `cone`, `asset` |
| `assetId` | string | **Required when `type` is `asset`**; references an asset row |
| `position` | [x, y, z] numbers | Meters, pivot in world space |
| `rotation` | [x, y, z] numbers | Radians, Euler XYZ about the pivot |
| `scale` | [x, y, z] numbers | Factors about the pivot; components must be non-zero |
| `dimensions` | object | Geometry parameters in meters (all > 0 when present): box `width/height/depth`; sphere `radius`; cylinder `radiusTop/radiusBottom/height`; plane `width/height`; cone `radius/height` |
| `material` | object | `color` (#rrggbb, required); `metalness`, `roughness`, `opacity` 0..1 |
| `visible` | boolean | Hidden objects are not rendered but stay in the document |

## Revision semantics

- A scene is created with `revision: 0` and an empty `objects` array
  (default lighting/environment from `SceneService.emptySceneDoc`).
- `PUT /api/v1/projects/{projectId}/scenes/{sceneId}` takes the **full**
  scene document. The body's `revision` must equal the stored revision;
  otherwise the server returns **409 Conflict** ("stale revision") and
  nothing is written.
- On a successful save the server sets `revision` to stored + 1, stores the
  document in `scenes.state` (JSONB), and appends a row to
  `scene_versions` with that revision and a snapshot of the state.
- Validation: the document is checked against the JSON Schema (via
  `SceneValidator`, networknt json-schema-validator) plus the extra rules
  above (`assetId` required for asset objects, non-zero scale). Failures
  return **400** with the violations listed.
- The MCP tool `scene.validate` performs the same validation over stdio.

## Demo scene ("Studio Scene")

Seeded on first start (see `DemoSeeder`): a plane floor (10×10 m, rotated
-π/2 about X so it lies flat), a wood-tone box table (1.8×0.75×0.9 m) at
the center, two box chairs beside it, a grey cylinder column at a corner,
a blue sphere resting on the table, and an orange cone nearby. Directional
light (intensity 1.2, position [5, 8, 5], shadows on), ambient 0.6, grid
visible, grid size 20. Revision 0.

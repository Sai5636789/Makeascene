# Scene schema

Authoritative contract: `shared-contracts/scene-schema.json`
(JSON Schema draft-07; mirrored in `backend/src/main/resources/scene-schema.json`). The TypeScript mirror is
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
| `scale` | [x, y, z] numbers | Factors about the pivot; components must be positive (> 0) |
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
  above (`assetId` required for asset objects, positive scale). Failures
  return **400** with the violations listed.
- **Export / import use this exact document:** `GET /api/v1/scenes/{id}`
  returns the document as `state` — that JSON is the export file, and
  `POST .../import` accepts the same document back (its `sceneId`,
  `name`, and `revision` are ignored and forced to the target scene).
  Import validates it twice (schema, then spatial) before writing
  anything; see `docs/api-contracts.md`.
- The MCP tool `validate_layout` performs the same validation over the
  MCP endpoint (`POST /mcp`), plus the spatial checks in
  `docs/mcp-tools.md`.

## Room construction convention

A room is represented as plain scene objects (schema v1 is unchanged — no
new object type). `SceneDomainService.createRoom` builds:

- **Floor**: type `plane`, name exactly `Floor`, position `[0, 0, 0]`,
  rotation `[-π/2, 0, 0]` (lying flat), dimensions `width × depth`
  (plane `width` = room width, plane `height` = room depth).
- **Walls**: type `box`, names exactly `Wall North`, `Wall South`,
  `Wall East`, `Wall West`; height = room height, thickness =
  `wallThickness`, pivot y = `height / 2` (standing on the floor).
  Walls are centered on the floor edge lines: North at `z = -depth/2`,
  South at `z = +depth/2`, East at `x = +width/2`, West at `x = -width/2`.
  North/South walls span `width + 2 × wallThickness` (covering the
  corners); East/West walls span `depth` (fitting between them).
- **Ceiling** (only when requested): type `plane`, name exactly `Ceiling`,
  position `[0, height, 0]`, rotation `[+π/2, 0, 0]`, dimensions
  `width × depth`. **No ceiling by default.**
- **Room bounds** = the floor rectangle: `x ∈ [-width/2, +width/2]`,
  `z ∈ [-depth/2, +depth/2]`, centered on the floor position.
- `createRoom` replaces any existing room objects (same names) in the
  same revision bump. Materials: `floorMaterial` / `wallMaterial` are
  `#rrggbb` color strings or material objects; defaults are floor
  `#9c8a70`, walls `#e8e4dc`.

## Spatial validation

`SpatialValidationService` (package `com.scenemind.spatial`) validates a
scene document against deterministic geometry rules; see
`docs/architecture.md` for the endpoint. AABBs are computed from
dimensions + position + scale + rotation (Euler XYZ, R = Rx·Ry·Rz) about
the pivot (geometric center). Contact tolerance defaults to 0.02 m
(`scenemind.spatial.contact-tolerance`); the candidate-position grid step
defaults to 0.25 m (`scenemind.spatial.grid-step`).

- **Collision**: two furniture volumes intersecting beyond the tolerance
  on every axis. Overlap at/below tolerance on a face is contact, not a
  collision — furniture touching the floor is valid, and an object whose
  footprint sits inside another object's top face with the vertical gap
  within tolerance is validly resting on it.
- **Out-of-bounds**: AABB outside the floor rectangle, below the floor
  (y < 0), or intersecting a wall.
- **Support**: an object not resting on the floor (bottom y ≈ 0) or fully
  on another object's top face is `UNSUPPORTED_PLACEMENT` (error); resting
  with the footprint overhanging the supporter is `PARTIAL_SUPPORT`
  (warning).
- **Architectural geometry is excluded from furniture collisions**:
  Floor, `Wall *`, Ceiling, and any asset in the `Architecture` category
  (window, door) never collide with furniture.
- **Other issues**: `INVALID_SCALE` (scale ≤ 0 or non-finite),
  `INVALID_ASSET_REFERENCE` (assetId not in the catalog),
  `INVALID_COORDINATES` (non-finite numbers).
- **Status**: `INVALID` if any ERROR issue, `WARNING` if only warnings,
  else `VALID`. Collision/out-of-bounds issues carry a
  `suggestedCorrection` plus a structured `suggestions[]` entry with a
  candidate position from a deterministic grid scan (rows north→south,
  west→east, first fit where the object rests on the floor without
  collision; `null` when no free position exists or the scene has no
  floor).

## Asset catalog

The 15 procedural assets are seeded by Flyway V2 into `asset_catalog`
(global, not project-scoped) and served at `GET /api/v1/assets`
(`?category=` filter) and `GET /api/v1/assets/{id}`. Dimensions are
**width × height × depth** in meters. Every asset is licensed
`Procedural (SceneMind, CC0)`; `thumbnail` is a `procedural:<id>`
reference (geometry is generated in-app); `pivotConvention` is `center`
for all. Object `type: "asset"` may omit `dimensions` — the domain
service fills them from the catalog.

| id | name | category | dimensions (w×h×d) |
|---|---|---|---|
| sofa | Sofa | Living | 2.0 × 0.85 × 0.9 |
| armchair | Armchair | Living | 0.85 × 0.95 × 0.85 |
| coffee-table | Coffee Table | Living | 1.2 × 0.45 × 0.6 |
| dining-table | Dining Table | Dining | 1.8 × 0.75 × 0.9 |
| dining-chair | Dining Chair | Dining | 0.45 × 0.9 × 0.5 |
| office-desk | Office Desk | Office | 1.6 × 0.75 × 0.8 |
| office-chair | Office Chair | Office | 0.6 × 1.1 × 0.6 |
| television | Television | Living | 1.25 × 0.75 × 0.08 |
| bookshelf | Bookshelf | Office | 1.0 × 2.0 × 0.35 |
| bed | Bed | Bedroom | 2.0 × 0.6 × 1.6 |
| floor-lamp | Floor Lamp | Lighting | 0.4 × 1.6 × 0.4 |
| indoor-plant | Indoor Plant | Decor | 0.5 × 1.0 × 0.5 |
| window | Window | Architecture | 1.2 × 1.4 × 0.1 |
| door | Door | Architecture | 0.9 × 2.1 × 0.08 |
| cabinet | Cabinet | Storage | 1.2 × 1.8 × 0.5 |

## Object endpoints (revision semantics)

Object mutations live in `SceneDomainService` — one service, one
persistence path: check `expectedRevision`, apply to the JSONB state,
bump the revision server-side, write a `scene_versions` row, all in one
transaction. A stale revision returns **409** with a structured body
`{code: "STALE_REVISION", message, currentRevision}`. Invalid input
(non-finite numbers, non-positive dimensions/scales, unknown `assetId`,
malformed UUIDs) returns **400**. `SceneService` is a thin facade over
the domain service; the Day 1 full-document `PUT` save is unchanged.
Every object route exists as `/api/v1/scenes/{id}/...` and as the
project-scoped mirror `/api/v1/projects/{projectId}/scenes/{sceneId}/...`.

## Demo scene ("Studio Scene")

Seeded on first start (see `DemoSeeder`): a plane floor (10×10 m, rotated
-π/2 about X so it lies flat), a wood-tone box table (1.8×0.75×0.9 m) at
the center, two box chairs beside it, a grey cylinder column at a corner,
a blue sphere resting on the table, and an orange cone nearby. Directional
light (intensity 1.2, position [5, 8, 5], shadows on), ambient 0.6, grid
visible, grid size 20. Revision 0.

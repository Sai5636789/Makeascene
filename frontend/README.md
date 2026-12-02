# SceneMind AI — Frontend

Angular 22 + Three.js interactive 3D scene editor (Day 1 of the SceneMind AI MVP).

- **Repo:** https://github.com/Sai5636789/Makeascene (target repo; local-only work until Sai approves a push)
- **Stack:** Angular 22.3, TypeScript, standalone components, Angular Material, SCSS, three 0.187, RxJS signals. Tests run on Vitest via Angular's `@angular/build:unit-test` builder — no Chrome needed.

## Run

```bash
npm install
npm start          # ng serve with proxy.conf.json: /api -> http://localhost:8080
npm run build      # production build
npm test           # Vitest, one-shot: npx ng test --watch=false
```

The backend must be running on `http://localhost:8080`. The editor talks to the
real backend only — there is no stub or mock data anywhere. If the backend is
down, the dashboard and editor show a plain "unreachable" error.

## Zone.js (do not remove)

Angular is configured with `provideZoneChangeDetection()` and
`"polyfills": ["zone.js"]` in `angular.json` (zone.js 0.15.x). Without the
polyfill the app renders a blank white page in a real browser while every
endpoint check passes (lesson learned on SyncSpace).

## Backend contract (verified against the Day 1 Spring Boot controllers)

- `POST /api/v1/auth/login` / `/api/v1/auth/register` — flat response
  `{token, userId, email, displayName}`; register body is
  `{email, password, displayName}`. JWT is stored in `localStorage` and sent
  as `Authorization: Bearer …` on `/api` requests.
- `GET /api/v1/projects`, `POST /api/v1/projects` — `{name, description}`.
- `GET /api/v1/projects/:projectId/scenes`, `POST …/scenes` — `{name}`.
- `GET /api/v1/projects/:projectId/scenes/:sceneId`
- `PUT /api/v1/projects/:projectId/scenes/:sceneId` — body is the full scene
  document; `revision` must equal the stored revision or the server answers
  409 (the editor then shows the conflict and reloads). The server increments
  the revision and returns it.
- Scene endpoints return a `SceneResponse` envelope
  `{id, projectId, name, revision, state, …}` — the scene document lives in
  `state`, not at the top level (`ApiService` unwraps it).
- `GET /api/v1/health` — backend status probe.
- Asset/room/object endpoints (flat `/api/v1/scenes/:sceneId` routes):
  `GET /api/v1/assets`, `GET /api/v1/assets/:id`,
  `POST …/scenes/:sceneId/room` (`{expectedRevision, width, depth, height, wallThickness, floorMaterial, wallMaterial}`),
  `POST …/scenes/:sceneId/objects` (`{expectedRevision, object}`),
  `PATCH …/scenes/:sceneId/objects/:objectId` (`{expectedRevision, …partial}`),
  `DELETE …/scenes/:sceneId/objects/:objectId` (`{expectedRevision}`),
  `POST …/scenes/:sceneId/validate`. Every mutation returns the new
  `revision`; a stale `expectedRevision` gets 409 and the editor reloads
  the authoritative scene. These are implemented against the contract —
  see "Asset library" below for the live status.

## Asset library, rooms, and persistence

- **Library** (`core/assets/` + `features/editor/asset-library.component.ts`):
  15 procedural assets (sofa, armchair, coffee table, dining table,
  dining chair, office desk, office chair, television, bookshelf, bed,
  floor lamp, indoor plant, window, door, cabinet) with exact catalog
  ids/names/categories/dimensions — the same list the backend serves
  from `GET /api/v1/assets`. Each asset is built from grouped Three.js
  primitives by a builder in `asset-builders.ts` (never a single box),
  centered on the pivot with exact catalog bounding-box dimensions.
  Thumbnails are real offscreen WebGL renders (fixed 3/4 camera, neutral
  background), cached as data URLs by `ThumbnailService`. Search matches
  name/description/tags; category chips filter the 8 categories. Clicking
  an asset adds it via `POST …/objects` at a free position inside the room
  bounds (or near the origin); on 409 the scene reloads and the add retries
  once. If the assets endpoint is unreachable, the identical built-in
  catalog is shown and the panel says so.
- **Rooms** (`features/editor/room-builder.component.ts`): width/depth/
  height/wall-thickness/floor-material/wall-material inputs (defaults
  6 × 5 × 2.7 m, 0.15 m walls); "Create room" calls `POST …/room` and
  renders floor + walls. Replacing an existing room asks first, deletes
  the old room objects, then creates the new one. "Hide walls" hides wall
  objects from view without deleting them. Room membership is remembered
  from the create response and in `localStorage`, so it survives refresh;
  a lone "Floor" plane (the seeded demo scene) is not treated as a room.
- **Persistence** (`core/services/scene-sync.service.ts`): when a gizmo
  drag finishes, the transform is persisted once via `PATCH …/objects/:id`
  with the current revision — never on every mousemove. The local revision
  is adopted from each mutation response; on 409 the scene reloads from
  GET and a toast says "Scene changed elsewhere — reloaded latest
  revision". The Save button still uses the full-document PUT. Scenes
  reload from GET on open, so they survive a browser refresh.
- **Validation tab**: "Run server validation" calls `POST …/validate` and
  shows status (VALID/WARNING/INVALID), each issue with its message and
  suggested correction, and a "Move to suggested position" action where
  the backend returns a placement. Loading and failure states are shown
  in the UI; the live client-side checks remain below.

## Demo scene ("makeascene")

The backend seeds a demo account (`demo@scenemind.local` / `DemoPass123!`),
project **Demo Studio**, and scene **Studio Scene** (7 procedural primitives).
The dashboard and the login page both have an **Open demo scene** action
(`DemoService`): if not authenticated it signs in silently with the demo
account, finds "Demo Studio" / "Studio Scene", and opens the editor. If the
project or scene is missing it shows a clear error — it never opens an empty
scene and never fakes the demo contents.

## Layout

- `src/app/core/` — `models/scene.ts` (re-exports `shared-contracts/scene-schema.ts`,
  never redefined), `services/` (auth, api, scene-state, rendering, validation,
  demo), `utils/transform-math.ts`, `guards/`, `interceptors/`.
- `src/app/features/auth/` — login / register (real backend auth).
- `src/app/features/dashboard/` — project list, create-project dialog, scenes per project, demo card.
- `src/app/features/editor/` — editor shell (toolbar, resizable panels, status bar),
  viewport (Three.js host), hierarchy, asset library, properties panel,
  validation panel, AI agent panel (disabled until the agent backend exists).

`SceneStateService` is the single source of truth for scene state; the
viewport, hierarchy, and properties panel all read/write through it.
`RenderingService` owns one `WebGLRenderer` for the editor's lifetime and is
never recreated per scene update. Rotations are stored in radians (Euler XYZ)
and displayed in degrees. `SceneSyncService` owns the incremental server
mutations (add/patch/delete object, room, validate) with the revision
discipline above; the full-document Save still goes through `ApiService`.

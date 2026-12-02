/**
 * Pure client-side spawn placement. No Angular or Three.js dependency,
 * so it is unit-testable in Node.
 *
 * Mirrors the backend validator (`SpatialValidationService` /
 * `SpatialMath`): the pivot is the geometric center of the bounding box,
 * the world AABB comes from dimensions + position + scale + Euler-XYZ
 * rotation, and a collision is an overlap deeper than the 0.02 m contact
 * tolerance on ALL three axes — touching or resting on something is
 * contact, not a collision.
 *
 * Architectural objects (Floor, Ceiling, Wall *, and Architecture-category
 * assets such as Window and Door) never take part in furniture collisions.
 * Walls are still obstacles in the scan, because the backend rejects
 * furniture intersecting a wall as OUT_OF_BOUNDS — and walls sit centred
 * on the floor edges, so they intrude half their thickness into the room;
 * a spawn clamped only to the floor rectangle could still be INVALID.
 */
import { ASSET_BY_ID, AssetDefinition } from '../assets/asset-catalog';
import { SceneObject, Vec3 } from '../models/scene';

/** Overlap at or below this depth (m) on any axis is contact, not a collision. */
export const CONTACT_TOLERANCE = 0.02;
/** Grid step (m) of the spawn scan — same as the backend suggestion search. */
export const SPAWN_GRID_STEP = 0.25;
/** Half-size (m) of the no-room search square centred on the origin. */
export const NO_ROOM_SEARCH_RADIUS = 5;

/** World-space AABB: [minX, minY, minZ, maxX, maxY, maxZ]. */
export type Aabb = [number, number, number, number, number, number];

/** Room footprint the scan stays inside; structurally the state's RoomBounds. */
export interface SpawnBounds {
  width: number;
  depth: number;
  centerX: number;
  centerZ: number;
}

/** Overlap depth of two AABBs on one axis; <= 0 means no overlap there. */
export function overlapDepth(minA: number, maxA: number, minB: number, maxB: number): number {
  return Math.min(maxA, maxB) - Math.max(minA, minB);
}

/**
 * Rotate a vector by Euler angles in XYZ order, matching three.js
 * `Euler('XYZ')` and the backend's `SpatialMath.applyEulerXyz`:
 * the matrix is R = Rx * Ry * Rz.
 */
export function applyEulerXyz(v: Vec3, rot: Vec3): Vec3 {
  const cx = Math.cos(rot[0]);
  const sx = Math.sin(rot[0]);
  const cy = Math.cos(rot[1]);
  const sy = Math.sin(rot[1]);
  const cz = Math.cos(rot[2]);
  const sz = Math.sin(rot[2]);
  const m00 = cy * cz;
  const m01 = -cy * sz;
  const m02 = sy;
  const m10 = cx * sz + sx * sy * cz;
  const m11 = cx * cz - sx * sy * sz;
  const m12 = -sx * cy;
  const m20 = sx * sz - cx * sy * cz;
  const m21 = sx * cz + cx * sy * sz;
  const m22 = cx * cy;
  return [
    m00 * v[0] + m01 * v[1] + m02 * v[2],
    m10 * v[0] + m11 * v[1] + m12 * v[2],
    m20 * v[0] + m21 * v[1] + m22 * v[2],
  ];
}

/**
 * World-space AABB of a box with the given half extents about its pivot,
 * or null when an input is not finite.
 */
export function worldAabbAt(position: Vec3, rotation: Vec3, scale: Vec3, half: Vec3): Aabb | null {
  if (
    !position.every(Number.isFinite) ||
    !rotation.every(Number.isFinite) ||
    !scale.every(Number.isFinite) ||
    !half.every(Number.isFinite)
  ) {
    return null;
  }
  let minX = Infinity;
  let minY = Infinity;
  let minZ = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  let maxZ = -Infinity;
  for (let i = 0; i < 8; i++) {
    const corner: Vec3 = [
      (i & 1) === 0 ? -half[0] : half[0],
      (i & 2) === 0 ? -half[1] : half[1],
      (i & 4) === 0 ? -half[2] : half[2],
    ];
    const scaled: Vec3 = [corner[0] * scale[0], corner[1] * scale[1], corner[2] * scale[2]];
    const rotated = applyEulerXyz(scaled, rotation);
    const x = rotated[0] + position[0];
    const y = rotated[1] + position[1];
    const z = rotated[2] + position[2];
    minX = Math.min(minX, x);
    minY = Math.min(minY, y);
    minZ = Math.min(minZ, z);
    maxX = Math.max(maxX, x);
    maxY = Math.max(maxY, y);
    maxZ = Math.max(maxZ, z);
  }
  return [minX, minY, minZ, maxX, maxY, maxZ];
}

function finite3(a: number | undefined, b: number | undefined, c: number | undefined): boolean {
  return (
    typeof a === 'number' &&
    typeof b === 'number' &&
    typeof c === 'number' &&
    Number.isFinite(a) &&
    Number.isFinite(b) &&
    Number.isFinite(c)
  );
}

/**
 * Half extents of an object's local bounding box about its pivot, or null
 * when the dimensions are unusable. Same per-type rules as the backend:
 * a plane's local frame is XY (zero thickness in Z); an asset uses its
 * catalog dimensions when known, else the dimensions stored on the object.
 */
export function halfExtentsFor(obj: SceneObject): Vec3 | null {
  const d = obj.dimensions;
  switch (obj.type) {
    case 'box':
      return finite3(d.width, d.height, d.depth)
        ? [(d.width as number) / 2, (d.height as number) / 2, (d.depth as number) / 2]
        : null;
    case 'sphere':
      return typeof d.radius === 'number' && Number.isFinite(d.radius)
        ? [d.radius, d.radius, d.radius]
        : null;
    case 'cylinder': {
      if (!finite3(d.radiusTop, d.radiusBottom, d.height)) return null;
      const r = Math.max(d.radiusTop as number, d.radiusBottom as number);
      return [r, (d.height as number) / 2, r];
    }
    case 'cone':
      return finite3(d.radius, d.height, d.height)
        ? [d.radius as number, (d.height as number) / 2, d.radius as number]
        : null;
    case 'plane':
      // Raw PlaneGeometry lies in the XY plane; the schema rotation lays it flat.
      return finite3(d.width, d.height, d.height)
        ? [(d.width as number) / 2, (d.height as number) / 2, 0]
        : null;
    case 'asset': {
      const catalog = obj.assetId ? ASSET_BY_ID.get(obj.assetId) : undefined;
      const dims = catalog ? catalog.dimensions : d;
      return finite3(dims.width, dims.height, dims.depth)
        ? [(dims.width as number) / 2, (dims.height as number) / 2, (dims.depth as number) / 2]
        : null;
    }
    default:
      return null;
  }
}

/** World-space AABB of a scene object, or null when it cannot be computed. */
export function worldAabb(obj: SceneObject): Aabb | null {
  const half = halfExtentsFor(obj);
  if (!half) return null;
  if (obj.scale.some((s) => s <= 0)) return null;
  return worldAabbAt(obj.position, obj.rotation, obj.scale, half);
}

/**
 * True for Floor, Ceiling, Wall *, and Architecture-category assets
 * (Window, Door). Mirrors the backend's `isArchitectural`.
 */
export function isArchitectural(obj: SceneObject): boolean {
  if (obj.name === 'Floor' || obj.name === 'Ceiling') return true;
  if (obj.name.startsWith('Wall ')) return true;
  if (obj.type === 'asset' && obj.assetId) {
    return ASSET_BY_ID.get(obj.assetId)?.category === 'Architecture';
  }
  return false;
}

/** True for the room wall boxes ("Wall North" etc.). */
export function isWall(obj: SceneObject): boolean {
  return obj.name.startsWith('Wall ');
}

/** True when two AABBs overlap beyond the contact tolerance on all three axes. */
export function aabbsCollide(a: Aabb, b: Aabb): boolean {
  return (
    overlapDepth(a[0], a[3], b[0], b[3]) > CONTACT_TOLERANCE &&
    overlapDepth(a[1], a[4], b[1], b[4]) > CONTACT_TOLERANCE &&
    overlapDepth(a[2], a[5], b[2], b[5]) > CONTACT_TOLERANCE
  );
}

function round3(value: number): number {
  return Math.round(value * 1000) / 1000;
}

/**
 * First free spawn position for a catalog asset, scanning a 0.25 m grid
 * rows north to south then west to east — the same order as the backend
 * suggestion search — with the asset resting on the floor
 * (y = height / 2, rotation 0, scale 1).
 *
 * With a room, candidates stay inside the floor rectangle and clear of
 * every furniture AABB and wall. Without a room, the scan covers a
 * 10 × 10 m square around the origin and checks furniture only.
 * Architectural objects other than walls never block a spawn.
 *
 * Returns null when no free position exists (the asset does not fit in
 * the room at all, or every grid cell collides).
 */
export function findFreeSpawnPosition(
  asset: AssetDefinition,
  objects: SceneObject[],
  bounds: SpawnBounds | null,
): Vec3 | null {
  const half: Vec3 = [
    asset.dimensions.width / 2,
    asset.dimensions.height / 2,
    asset.dimensions.depth / 2,
  ];
  const y = asset.dimensions.height / 2;

  // Obstacles: every furniture AABB, plus the walls (see the module doc).
  // The floor, ceiling, and Window/Door assets are excluded.
  const obstacles: Aabb[] = [];
  for (const obj of objects) {
    if (isWall(obj)) {
      const aabb = worldAabb(obj);
      if (aabb) obstacles.push(aabb);
      continue;
    }
    if (isArchitectural(obj)) continue;
    const aabb = worldAabb(obj);
    if (aabb) obstacles.push(aabb);
  }

  let minCx: number;
  let maxCx: number;
  let minCz: number;
  let maxCz: number;
  if (bounds) {
    const minX = bounds.centerX - bounds.width / 2;
    const maxX = bounds.centerX + bounds.width / 2;
    const minZ = bounds.centerZ - bounds.depth / 2;
    const maxZ = bounds.centerZ + bounds.depth / 2;
    minCx = minX + half[0];
    maxCx = maxX - half[0];
    minCz = minZ + half[2];
    maxCz = maxZ - half[2];
  } else {
    minCx = -NO_ROOM_SEARCH_RADIUS + half[0];
    maxCx = NO_ROOM_SEARCH_RADIUS - half[0];
    minCz = -NO_ROOM_SEARCH_RADIUS + half[2];
    maxCz = NO_ROOM_SEARCH_RADIUS - half[2];
  }
  if (minCx > maxCx + 1e-9 || minCz > maxCz + 1e-9) return null;

  for (let z = minCz; z <= maxCz + 1e-9; z += SPAWN_GRID_STEP) {
    for (let x = minCx; x <= maxCx + 1e-9; x += SPAWN_GRID_STEP) {
      const cx = Math.min(x, maxCx);
      const cz = Math.min(z, maxCz);
      const candidate: Aabb = [
        cx - half[0],
        0,
        cz - half[2],
        cx + half[0],
        asset.dimensions.height,
        cz + half[2],
      ];
      if (obstacles.some((o) => aabbsCollide(candidate, o))) continue;
      return [round3(cx), y, round3(cz)];
    }
  }
  return null;
}

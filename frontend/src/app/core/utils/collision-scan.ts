/**
 * Pure all-pairs collision scan over scene objects. No Angular, no
 * Three.js — the same code runs on the main thread (tests, fallback) and
 * inside the collision Web Worker (`core/workers/collision.worker.ts`),
 * so both paths return identical results.
 *
 * Rules mirror the backend validator via `spatial-placement`:
 * world AABBs from dimensions + position + scale + Euler-XYZ rotation,
 * overlap deeper than the 0.02 m contact tolerance on ALL axes counts as
 * a collision (touching/resting is contact), and architectural objects
 * (floor, ceiling, walls, windows, doors) never collide with furniture.
 */
import { SceneObject } from '../models/scene';
import { aabbsCollide, isArchitectural, overlapDepth, worldAabb } from './spatial-placement';

export interface CollisionPair {
  aId: string;
  aName: string;
  bId: string;
  bName: string;
  /** Overlap depth per axis [x, y, z] in metres (all > contact tolerance). */
  overlap: [number, number, number];
}

export interface CollisionScanResult {
  pairs: CollisionPair[];
  /** Objects that took part (non-architectural with a computable AABB). */
  scannedObjects: number;
  /** Objects skipped because their AABB could not be computed. */
  skippedObjects: number;
}

export function findCollisions(objects: SceneObject[]): CollisionScanResult {
  const entries: { obj: SceneObject; aabb: NonNullable<ReturnType<typeof worldAabb>> }[] = [];
  let skipped = 0;
  for (const obj of objects) {
    if (isArchitectural(obj)) continue;
    const aabb = worldAabb(obj);
    if (!aabb) {
      skipped++;
      continue;
    }
    entries.push({ obj, aabb });
  }

  const pairs: CollisionPair[] = [];
  for (let i = 0; i < entries.length; i++) {
    for (let j = i + 1; j < entries.length; j++) {
      const a = entries[i];
      const b = entries[j];
      if (!aabbsCollide(a.aabb, b.aabb)) continue;
      pairs.push({
        aId: a.obj.id,
        aName: a.obj.name,
        bId: b.obj.id,
        bName: b.obj.name,
        overlap: [
          overlapDepth(a.aabb[0], a.aabb[3], b.aabb[0], b.aabb[3]),
          overlapDepth(a.aabb[1], a.aabb[4], b.aabb[1], b.aabb[4]),
          overlapDepth(a.aabb[2], a.aabb[5], b.aabb[2], b.aabb[5]),
        ],
      });
    }
  }
  return { pairs, scannedObjects: entries.length, skippedObjects: skipped };
}

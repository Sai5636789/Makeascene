import { describe, expect, it } from 'vitest';
import { ASSET_BY_ID, AssetDefinition } from '../assets/asset-catalog';
import { SceneObject, Vec3 } from '../models/scene';
import {
  aabbsCollide,
  findFreeSpawnPosition,
  isArchitectural,
  SpawnBounds,
  worldAabb,
} from './spatial-placement';

const ROOM: SpawnBounds = { width: 6, depth: 5, centerX: 0, centerZ: 0 };

function makeObject(partial: Partial<SceneObject> & Pick<SceneObject, 'id' | 'name' | 'type'>): SceneObject {
  return {
    position: [0, 0, 0],
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    dimensions: { width: 1, height: 1, depth: 1 },
    material: { color: '#888888' },
    visible: true,
    ...partial,
  };
}

function assetObject(asset: AssetDefinition, position: Vec3): SceneObject {
  return makeObject({
    id: `test-${asset.id}`,
    name: asset.name,
    type: 'asset',
    assetId: asset.id,
    position,
    dimensions: { ...asset.dimensions },
  });
}

/**
 * Room objects exactly as the backend builds them (POST .../room):
 * a Floor plane plus Wall North/South/East/West boxes centred on the
 * floor edges, so the walls intrude half their thickness into the room.
 */
function roomObjects(width = 6, depth = 5, height = 2.7, t = 0.15): SceneObject[] {
  const halfH = height / 2;
  return [
    makeObject({
      id: 'floor',
      name: 'Floor',
      type: 'plane',
      position: [0, 0, 0],
      rotation: [-Math.PI / 2, 0, 0],
      dimensions: { width, height: depth },
    }),
    makeObject({
      id: 'wall-n',
      name: 'Wall North',
      type: 'box',
      position: [0, halfH, -depth / 2],
      dimensions: { width: width + 2 * t, height, depth: t },
    }),
    makeObject({
      id: 'wall-s',
      name: 'Wall South',
      type: 'box',
      position: [0, halfH, depth / 2],
      dimensions: { width: width + 2 * t, height, depth: t },
    }),
    makeObject({
      id: 'wall-e',
      name: 'Wall East',
      type: 'box',
      position: [width / 2, halfH, 0],
      dimensions: { width: t, height, depth },
    }),
    makeObject({
      id: 'wall-w',
      name: 'Wall West',
      type: 'box',
      position: [-width / 2, halfH, 0],
      dimensions: { width: t, height, depth },
    }),
  ];
}

function asset(id: string): AssetDefinition {
  const found = ASSET_BY_ID.get(id);
  if (!found) throw new Error(`no asset ${id} in catalog`);
  return found;
}

/** True when the candidate AABB at `position` collides with any object in `objects`. */
function collidesAt(assetDef: AssetDefinition, position: Vec3, objects: SceneObject[]): boolean {
  const placed = assetObject(assetDef, position);
  const aabb = worldAabb(placed);
  if (!aabb) throw new Error('no AABB for placed asset');
  return objects.some((o) => {
    const other = worldAabb(o);
    return other !== null && aabbsCollide(aabb, other);
  });
}

describe('spatial-placement', () => {
  it('computes the floor plane AABB flat on the ground', () => {
    const floor = roomObjects()[0];
    const aabb = worldAabb(floor);
    expect(aabb).not.toBeNull();
    const [minX, minY, minZ, maxX, maxY, maxZ] = aabb as NonNullable<typeof aabb>;
    // toBeCloseTo: rotating by -PI/2 leaves a ~1e-16 residue in Y.
    expect(minX).toBeCloseTo(-3, 9);
    expect(minY).toBeCloseTo(0, 9);
    expect(minZ).toBeCloseTo(-2.5, 9);
    expect(maxX).toBeCloseTo(3, 9);
    expect(maxY).toBeCloseTo(0, 9);
    expect(maxZ).toBeCloseTo(2.5, 9);
  });

  it('rotates a box AABB with the Y rotation (extents swap)', () => {
    const box = makeObject({
      id: 'box',
      name: 'Box',
      type: 'box',
      position: [0, 0.5, 0],
      rotation: [0, Math.PI / 2, 0],
      dimensions: { width: 2, height: 1, depth: 0.5 },
    });
    const aabb = worldAabb(box);
    expect(aabb).not.toBeNull();
    const [minX, minY, minZ, maxX, maxY, maxZ] = aabb as NonNullable<typeof aabb>;
    expect(minX).toBeCloseTo(-0.25, 9);
    expect(maxX).toBeCloseTo(0.25, 9);
    expect(minY).toBeCloseTo(0, 9);
    expect(maxY).toBeCloseTo(1, 9);
    expect(minZ).toBeCloseTo(-1, 9);
    expect(maxZ).toBeCloseTo(1, 9);
  });

  it('treats Floor, walls, Ceiling, Window and Door as architectural, not furniture', () => {
    const room = roomObjects();
    expect(room.every(isArchitectural)).toBe(true);
    const window = assetObject(asset('window'), [0, 0.7, 0]);
    const door = assetObject(asset('door'), [0, 1.05, 0]);
    expect(isArchitectural(window)).toBe(true);
    expect(isArchitectural(door)).toBe(true);
    expect(isArchitectural(assetObject(asset('sofa'), [0, 0.45, 0]))).toBe(false);
  });

  it('returns a non-colliding position when one exists (empty 6x5 room)', () => {
    const coffeeTable = asset('coffee-table');
    const pos = findFreeSpawnPosition(coffeeTable, roomObjects(), ROOM);
    expect(pos).toEqual([-2.15, 0.225, -1.95]);
    if (!pos) throw new Error('expected a position');
    // Inside the floor rectangle and clear of every wall.
    expect(collidesAt(coffeeTable, pos, roomObjects())).toBe(false);
  });

  it('places Sofa, Coffee Table, Television in sequence with no collisions', () => {
    const room = roomObjects();
    const placed: SceneObject[] = [...room];
    const sofa = asset('sofa');
    const coffeeTable = asset('coffee-table');
    const television = asset('television');

    const sofaPos = findFreeSpawnPosition(sofa, placed, ROOM);
    expect(sofaPos).toEqual([-1.75, 0.45, -1.825]);
    if (!sofaPos) throw new Error('expected a sofa position');
    placed.push(assetObject(sofa, sofaPos));

    const tablePos = findFreeSpawnPosition(coffeeTable, placed, ROOM);
    expect(tablePos).toEqual([-0.15, 0.225, -1.95]);
    if (!tablePos) throw new Error('expected a table position');
    expect(collidesAt(coffeeTable, tablePos, placed)).toBe(false);
    placed.push(assetObject(coffeeTable, tablePos));

    const tvPos = findFreeSpawnPosition(television, placed, ROOM);
    expect(tvPos).toEqual([1.125, 0.375, -2.21]);
    if (!tvPos) throw new Error('expected a television position');
    expect(collidesAt(television, tvPos, placed)).toBe(false);
    placed.push(assetObject(television, tvPos));

    // Pairwise: no furniture object collides with any other.
    const furniture = placed.filter((o) => !isArchitectural(o));
    for (let i = 0; i < furniture.length; i++) {
      for (let j = i + 1; j < furniture.length; j++) {
        const a = worldAabb(furniture[i]);
        const b = worldAabb(furniture[j]);
        expect(a).not.toBeNull();
        expect(b).not.toBeNull();
        expect(aabbsCollide(a as NonNullable<typeof a>, b as NonNullable<typeof b>)).toBe(false);
      }
    }
  });

  it('returns null when the room is full', () => {
    const smallRoom: SpawnBounds = { width: 2, depth: 2, centerX: 0, centerZ: 0 };
    const packed = [
      ...roomObjects(2, 2),
      makeObject({ id: 'b1', name: 'Box 1', type: 'box', position: [-0.5, 0.5, -0.5] }),
      makeObject({ id: 'b2', name: 'Box 2', type: 'box', position: [0.5, 0.5, -0.5] }),
      makeObject({ id: 'b3', name: 'Box 3', type: 'box', position: [-0.5, 0.5, 0.5] }),
      makeObject({ id: 'b4', name: 'Box 4', type: 'box', position: [0.5, 0.5, 0.5] }),
    ];
    expect(findFreeSpawnPosition(asset('indoor-plant'), packed, smallRoom)).toBeNull();
  });

  it('returns null when the asset does not fit in the room at all', () => {
    const tinyRoom: SpawnBounds = { width: 1, depth: 1, centerX: 0, centerZ: 0 };
    expect(findFreeSpawnPosition(asset('sofa'), roomObjects(1, 1), tinyRoom)).toBeNull();
  });

  it('ignores architectural objects: a Window over the first cell does not block it', () => {
    const coffeeTable = asset('coffee-table');
    // No room: the first grid cell is (-4.4, 0.225, -4.7).
    const window = assetObject(asset('window'), [-4.4, 0.7, -4.7]);
    const pos = findFreeSpawnPosition(coffeeTable, [window], null);
    expect(pos).toEqual([-4.4, 0.225, -4.7]);
  });

  it('a furniture box over the first cell does block it', () => {
    const coffeeTable = asset('coffee-table');
    const blocker = makeObject({
      id: 'blocker',
      name: 'Box 1',
      type: 'box',
      position: [-4.4, 0.5, -4.7],
    });
    const pos = findFreeSpawnPosition(coffeeTable, [blocker], null);
    expect(pos).not.toBeNull();
    expect(pos).not.toEqual([-4.4, 0.225, -4.7]);
    if (!pos) throw new Error('expected a position');
    expect(collidesAt(coffeeTable, pos, [blocker])).toBe(false);
  });

  it('scans around the origin when there is no room', () => {
    const pos = findFreeSpawnPosition(asset('coffee-table'), [], null);
    expect(pos).toEqual([-4.4, 0.225, -4.7]);
  });
});

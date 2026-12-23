import { describe, expect, it } from 'vitest';
import { SceneObject } from '../models/scene';
import { findCollisions } from './collision-scan';

function box(id: string, name: string, position: [number, number, number]): SceneObject {
  return {
    id,
    name,
    type: 'box',
    position,
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    dimensions: { width: 1, height: 1, depth: 1 },
    material: { color: '#888888' },
    visible: true,
  };
}

describe('findCollisions (shared by worker and main-thread fallback)', () => {
  it('reports overlapping furniture with per-axis overlap', () => {
    const result = findCollisions([box('a', 'Table', [0, 0.5, 0]), box('b', 'Chair', [0.5, 0.5, 0])]);
    expect(result.scannedObjects).toBe(2);
    expect(result.pairs).toHaveLength(1);
    expect(result.pairs[0].aName).toBe('Table');
    expect(result.pairs[0].overlap[0]).toBeCloseTo(0.5);
    expect(result.pairs[0].overlap[1]).toBeCloseTo(1.0);
  });

  it('touching faces are contact, not collision', () => {
    const result = findCollisions([box('a', 'Table', [0, 0.5, 0]), box('b', 'Chair', [1, 0.5, 0])]);
    expect(result.pairs).toHaveLength(0);
  });

  it('architectural objects never collide', () => {
    const wall = box('w', 'Wall North', [0, 0.5, 0]);
    const result = findCollisions([wall, box('a', 'Table', [0, 0.5, 0])]);
    expect(result.scannedObjects).toBe(1);
    expect(result.pairs).toHaveLength(0);
  });

  it('separated objects and empty scenes are clean', () => {
    expect(findCollisions([]).pairs).toHaveLength(0);
    const result = findCollisions([box('a', 'A', [0, 0.5, 0]), box('b', 'B', [5, 0.5, 5])]);
    expect(result.pairs).toHaveLength(0);
  });
});

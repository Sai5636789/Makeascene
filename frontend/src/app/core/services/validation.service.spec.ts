import { describe, expect, it } from 'vitest';
import { validateScene } from './validation.service';
import { newEmptyScene, SceneObject } from '../models/scene';

function box(id: string, name: string, overrides: Partial<SceneObject> = {}): SceneObject {
  return {
    id,
    name,
    type: 'box',
    position: [0, 0.5, 0],
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    dimensions: { width: 1, height: 1, depth: 1 },
    material: { color: '#ff0000' },
    visible: true,
    ...overrides,
  };
}

describe('validateScene', () => {
  it('flags an empty scene', () => {
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Empty');
    const issues = validateScene(scene);
    expect(issues).toHaveLength(1);
    expect(issues[0].kind).toBe('empty');
  });

  it('is clean for a valid scene', () => {
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Ok');
    scene.objects.push(box('1', 'Box 1'));
    expect(validateScene(scene)).toEqual([]);
  });

  it('flags zero-scale objects', () => {
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Zero');
    scene.objects.push(box('1', 'Flat', { scale: [1, 0, 1] }));
    const issues = validateScene(scene);
    expect(issues.some((i) => i.kind === 'zero-scale' && i.objectId === '1')).toBe(true);
  });

  it('flags duplicate names', () => {
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Dup');
    scene.objects.push(box('1', 'Same'), box('2', 'Same'));
    const issues = validateScene(scene);
    expect(issues.filter((i) => i.kind === 'duplicate-name')).toHaveLength(2);
  });

  it('flags objects extending below y=0 but not ones resting on it', () => {
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Ground');
    scene.objects.push(box('1', 'On ground', { position: [0, 0.5, 0] }));
    scene.objects.push(box('2', 'Sunken', { position: [2, 0.25, 0] }));
    const issues = validateScene(scene);
    expect(issues.filter((i) => i.kind === 'below-ground').map((i) => i.objectId)).toEqual(['2']);
  });

  it('returns no issues for a null scene', () => {
    expect(validateScene(null)).toEqual([]);
  });
});

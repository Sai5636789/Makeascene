import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { SceneStateService } from './scene-state.service';
import { newEmptyScene } from '../models/scene';

describe('SceneStateService', () => {
  function setup() {
    TestBed.configureTestingModule({});
    const service = TestBed.inject(SceneStateService);
    service.loadScene(newEmptyScene('00000000-0000-4000-8000-000000000001', 'Test Scene'));
    return service;
  }

  it('starts empty with revision 0 and no selection', () => {
    const service = setup();
    expect(service.objectCount()).toBe(0);
    expect(service.revision()).toBe(0);
    expect(service.selectedObject()).toBeNull();
    expect(service.dirty()).toBe(false);
  });

  it('adds an object with defaults from the shared contract and selects it', () => {
    const service = setup();
    const obj = service.addObject('box');
    expect(service.objectCount()).toBe(1);
    expect(obj.type).toBe('box');
    expect(obj.dimensions).toEqual({ width: 1, height: 1, depth: 1 });
    expect(obj.rotation).toEqual([0, 0, 0]);
    expect(obj.scale).toEqual([1, 1, 1]);
    expect(obj.visible).toBe(true);
    expect(service.selectedId()).toBe(obj.id);
    expect(service.dirty()).toBe(true);
  });

  it('adds each procedural type with its default dimensions', () => {
    const service = setup();
    expect(service.addObject('sphere').dimensions).toEqual({ radius: 0.5 });
    expect(service.addObject('cylinder').dimensions).toEqual({ radiusTop: 0.5, radiusBottom: 0.5, height: 1 });
    expect(service.addObject('plane').dimensions).toEqual({ width: 2, height: 2 });
    // A new plane starts flat, like the seeded demo floor.
    const plane = service.objects().find((o) => o.type === 'plane');
    expect(plane?.rotation[0]).toBeCloseTo(-Math.PI / 2, 10);
    expect(service.addObject('cone').dimensions).toEqual({ radius: 0.5, height: 1 });
    expect(service.objectCount()).toBe(4);
  });

  it('selects, updates, and applies live transforms', () => {
    const service = setup();
    const obj = service.addObject('box');
    service.select(null);
    expect(service.selectedObject()).toBeNull();
    service.select(obj.id);
    expect(service.selectedObject()?.id).toBe(obj.id);
    service.updateObject(obj.id, { name: 'Table' });
    expect(service.selectedObject()?.name).toBe('Table');
    service.applyTransform(obj.id, [1, 2, 3], [0.5, 0, 0], [2, 2, 2]);
    const updated = service.selectedObject();
    expect(updated?.position).toEqual([1, 2, 3]);
    expect(updated?.rotation).toEqual([0.5, 0, 0]);
    expect(updated?.scale).toEqual([2, 2, 2]);
  });

  it('toggles visibility and renames', () => {
    const service = setup();
    const obj = service.addObject('sphere');
    service.toggleVisibility(obj.id);
    expect(service.selectedObject()?.visible).toBe(false);
    service.renameObject(obj.id, '  Ball  ');
    expect(service.selectedObject()?.name).toBe('Ball');
  });

  it('deletes the selected object and clears selection', () => {
    const service = setup();
    const a = service.addObject('box');
    service.addObject('sphere');
    service.select(a.id);
    service.deleteSelected();
    expect(service.objectCount()).toBe(1);
    expect(service.selectedId()).toBeNull();
    expect(service.objects()[0].type).toBe('sphere');
  });

  it('markSaved adopts the server revision and clears dirty', () => {
    const service = setup();
    service.addObject('box');
    expect(service.dirty()).toBe(true);
    const scene = service.scene();
    if (!scene) throw new Error('no scene');
    service.markSaved({ ...scene, revision: 3 });
    expect(service.revision()).toBe(3);
    expect(service.dirty()).toBe(false);
    expect(service.objectCount()).toBe(1);
  });

  it('throws when adding with no scene loaded', () => {
    TestBed.configureTestingModule({});
    const service = TestBed.inject(SceneStateService);
    expect(() => service.addObject('box')).toThrow('No scene loaded.');
  });

  it('applyServerRevision adopts the revision without clearing dirty', () => {
    const service = setup();
    service.addObject('box');
    expect(service.dirty()).toBe(true);
    service.applyServerRevision(4);
    expect(service.revision()).toBe(4);
    // A partial mutation does not persist other local edits, so dirty stays.
    expect(service.dirty()).toBe(true);
  });

  it('upsertObject replaces the server copy and selects it', () => {
    const service = setup();
    const obj = service.addObject('box');
    const serverCopy = { ...obj, name: 'Box 1 (server)', position: [3, 0.5, 0] as [number, number, number] };
    service.upsertObject(serverCopy);
    expect(service.objectCount()).toBe(1);
    expect(service.selectedObject()?.name).toBe('Box 1 (server)');
    expect(service.selectedObject()?.position).toEqual([3, 0.5, 0]);
  });

  it('tracks room objects and derives floor bounds', () => {
    const service = setup();
    const floor = service.addObject('plane');
    service.updateObject(floor.id, {
      name: 'Floor',
      dimensions: { width: 6, height: 5 },
      position: [0, 0.01, 0],
    });
    const wall = service.addObject('box');
    service.updateObject(wall.id, { name: 'Wall North' });
    service.setRoomObjectIds(service.scene()?.sceneId ?? '', [floor.id, wall.id]);
    expect(service.roomExists()).toBe(true);
    expect(service.roomFloorObject()?.id).toBe(floor.id);
    expect(service.roomWallIds()).toEqual([wall.id]);
    expect(service.roomBounds()).toEqual({ width: 6, depth: 5, centerX: 0, centerZ: 0 });
    service.setHideWalls(true);
    expect(service.hideWalls()).toBe(true);
  });

  it('re-derives room membership from object names after a reload', () => {
    const service = setup();
    const floor = service.addObject('plane');
    service.updateObject(floor.id, { name: 'Floor', dimensions: { width: 6, height: 5 } });
    const wall = service.addObject('box');
    service.updateObject(wall.id, { name: 'Wall North' });
    // Simulate a reload: loadScene re-derives from names (no stored ids).
    const scene = service.scene();
    if (!scene) throw new Error('no scene');
    service.loadScene({ ...scene, revision: 2 });
    expect(service.roomObjectIds().sort()).toEqual([floor.id, wall.id].sort());
    expect(service.roomBounds()?.width).toBe(6);
  });

  it('does not treat a lone floor as a room (seeded demo scene)', () => {
    const service = setup();
    const floor = service.addObject('plane');
    service.updateObject(floor.id, { name: 'Floor', dimensions: { width: 10, height: 10 } });
    const scene = service.scene();
    if (!scene) throw new Error('no scene');
    service.loadScene({ ...scene, revision: 2 });
    expect(service.roomObjectIds()).toEqual([]);
    expect(service.roomExists()).toBe(false);
    expect(service.roomBounds()).toBeNull();
  });

  it('applyRemoteObject upserts without stealing the selection or marking dirty', () => {
    const service = setup();
    const first = service.addObject('box');
    const second = service.addObject('box');
    expect(service.selectedId()).toBe(second.id);
    expect(service.dirty()).toBe(true);
    service.markSaved(service.scene()!);
    expect(service.dirty()).toBe(false);
    const remote = { ...first, position: [5, 0.5, 0] as [number, number, number] };
    service.applyRemoteObject(remote);
    expect(service.objects().find((o) => o.id === first.id)?.position).toEqual([5, 0.5, 0]);
    expect(service.selectedId()).toBe(second.id);
    expect(service.dirty()).toBe(false);
  });

  it('removeRemoteObject removes without marking dirty and clears a removed selection', () => {
    const service = setup();
    const first = service.addObject('box');
    const second = service.addObject('box');
    service.markSaved(service.scene()!);
    service.removeRemoteObject(first.id);
    expect(service.objects().map((o) => o.id)).toEqual([second.id]);
    expect(service.dirty()).toBe(false);
    expect(service.selectedId()).toBe(second.id);
    service.removeRemoteObject(second.id);
    expect(service.objects()).toEqual([]);
    expect(service.selectedId()).toBeNull();
    expect(service.dirty()).toBe(false);
  });
});

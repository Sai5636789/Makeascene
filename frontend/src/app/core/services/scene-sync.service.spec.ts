import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it, vi } from 'vitest';
import { from, of, throwError, type Observable } from 'rxjs';
import { SceneSyncService } from './scene-sync.service';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { ASSET_BY_ID } from '../assets/asset-catalog';
import { newEmptyScene, Scene, SceneObject } from '../models/scene';

function conflict(): HttpErrorResponse {
  return new HttpErrorResponse({ status: 409, statusText: 'Conflict', error: { currentRevision: 5 } });
}

/** The patchSceneObject mock's return shape, so a deferred mock type-checks against it. */
type PatchResult = {
  object: {
    id: string;
    name: string;
    type: string;
    position: number[];
    rotation: number[];
    scale: number[];
    dimensions: { width: number; height: number; depth: number };
    material: { color: string };
    visible: boolean;
  };
  revision: number;
};

/** An Observable that only emits when `release` is called with the PATCH response. */
function deferredPatch(): { observable: Observable<PatchResult>; release: (v: PatchResult) => void } {
  let release!: (v: PatchResult) => void;
  const observable = from(new Promise<PatchResult>((resolve) => { release = resolve; }));
  return { observable, release: (v: PatchResult) => release(v) };
}

function patchedBox(id: string, position: number[]): PatchResult {
  return {
    object: {
      id,
      name: 'Box 1',
      type: 'box',
      position,
      rotation: [0, 0, 0],
      scale: [1, 1, 1],
      dimensions: { width: 1, height: 1, depth: 1 },
      material: { color: '#4a90d9' },
      visible: true,
    },
    revision: 1,
  };
}

function setup(scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Test Scene')) {
  const reloaded: Scene = { ...newEmptyScene(scene.sceneId, 'Test Scene'), revision: 5 };
  const api = {
    getScene: vi.fn(() => of(reloaded)),
    addSceneObject: vi.fn((_sceneId: string, rev: number, object: unknown) =>
      of({ object, revision: rev + 1 }),
    ),
    patchSceneObject: vi.fn((_sceneId: string, id: string, rev: number, patch: Record<string, unknown>) =>
      of({
        object: {
          id,
          name: 'Box 1',
          type: 'box',
          position: [0, 0, 0],
          rotation: [0, 0, 0],
          scale: [1, 1, 1],
          dimensions: { width: 1, height: 1, depth: 1 },
          material: { color: '#4a90d9' },
          visible: true,
          ...patch,
        },
        revision: rev + 1,
      }),
    ),
    deleteSceneObject: vi.fn((_sceneId: string, _id: string, rev: number) =>
      of({ revision: rev + 1 }),
    ),
    createRoom: vi.fn((_sceneId: string, _req: unknown) =>
      of({ objectIds: ['floor-1', 'wall-1'], room: {}, revision: 3 }),
    ),
    saveScene: vi.fn((_projectId: string, scene: Scene) => of(scene)),
    validateScene: vi.fn(() => of({ status: 'VALID', issues: [], suggestions: [] })),
  };
  TestBed.configureTestingModule({
    providers: [{ provide: ApiService, useValue: api }],
  });
  const state = TestBed.inject(SceneStateService);
  state.loadScene(scene);
  const sync = TestBed.inject(SceneSyncService);
  sync.setContext('project-1', scene.sceneId);
  return { api, state, sync, scene, reloaded };
}

/** A scene with a room (Floor + 4 walls, as the backend builds them) and a Sofa at the centre. */
function roomScene(width = 6, depth = 5, withSofa = true): Scene {
  const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Room Scene');
  const height = 2.7;
  const t = 0.15;
  const halfH = height / 2;
  const base: Omit<SceneObject, 'id' | 'name' | 'type' | 'position' | 'dimensions'> = {
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    material: { color: '#888888' },
    visible: true,
  };
  const objects: SceneObject[] = [
    {
      ...base,
      id: 'floor',
      name: 'Floor',
      type: 'plane',
      position: [0, 0, 0],
      rotation: [-Math.PI / 2, 0, 0],
      dimensions: { width, height: depth },
    },
    {
      ...base,
      id: 'wall-n',
      name: 'Wall North',
      type: 'box',
      position: [0, halfH, -depth / 2],
      dimensions: { width: width + 2 * t, height, depth: t },
    },
    {
      ...base,
      id: 'wall-s',
      name: 'Wall South',
      type: 'box',
      position: [0, halfH, depth / 2],
      dimensions: { width: width + 2 * t, height, depth: t },
    },
    {
      ...base,
      id: 'wall-e',
      name: 'Wall East',
      type: 'box',
      position: [width / 2, halfH, 0],
      dimensions: { width: t, height, depth },
    },
    {
      ...base,
      id: 'wall-w',
      name: 'Wall West',
      type: 'box',
      position: [-width / 2, halfH, 0],
      dimensions: { width: t, height, depth },
    },
  ];
  if (withSofa) {
    objects.push({
      ...base,
      id: 'sofa-1',
      name: 'Sofa',
      type: 'asset',
      assetId: 'sofa',
      position: [0, 0.45, 0],
      dimensions: { width: 2.0, height: 0.9, depth: 0.85 },
    });
  }
  scene.objects = objects;
  return scene;
}

describe('SceneSyncService', () => {
  it('updates the local revision from a PATCH response', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    await sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    expect(api.patchSceneObject).toHaveBeenCalledTimes(1);
    expect(state.revision()).toBe(1);
    expect(state.selectedObject()?.position).toEqual([1, 2, 3]);
  });

  it('on 409 reloads the authoritative scene and tells the user', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    api.patchSceneObject.mockImplementationOnce(() => throwError(() => conflict()));
    await sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    expect(api.getScene).toHaveBeenCalledTimes(1);
    expect(state.revision()).toBe(5);
    expect(sync.toast()?.message).toContain('reloaded latest revision');
  });

  it('addAsset retries once after a 409 reload, then adopts the new revision', async () => {
    const { api, state, sync } = setup();
    const sofa = ASSET_BY_ID.get('sofa');
    if (!sofa) throw new Error('no sofa in catalog');
    api.addSceneObject
      .mockImplementationOnce(() => throwError(() => conflict()))
      .mockImplementationOnce((_sceneId: string, rev: number, object: unknown) =>
        of({ object, revision: rev + 1 }),
      );
    const added = await sync.addAsset(sofa);
    expect(added).not.toBeNull();
    expect(api.addSceneObject).toHaveBeenCalledTimes(2);
    expect(api.getScene).toHaveBeenCalledTimes(1);
    // Reloaded revision was 5; the retry sent 5 and got 6 back.
    expect(state.revision()).toBe(6);
    expect(state.objectCount()).toBe(1);
    expect(state.objects()[0].type).toBe('asset');
    expect(state.objects()[0].assetId).toBe('sofa');
  });

  it('addAsset surfaces a 400 as an error toast and adds nothing', async () => {    const { api, state, sync } = setup();
    const sofa = ASSET_BY_ID.get('sofa');
    if (!sofa) throw new Error('no sofa in catalog');
    api.addSceneObject.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Asset is too large for the room.' },
          }),
      ),
    );
    const added = await sync.addAsset(sofa);
    expect(added).toBeNull();
    expect(state.objectCount()).toBe(0);
    expect(sync.toast()?.message).toContain('Asset is too large for the room.');
    expect(sync.toast()?.kind).toBe('error');
  });

  it('addAsset places a Coffee Table clear of the Sofa in a 6x5 room', async () => {
    const { api, state, sync } = setup(roomScene());
    expect(state.roomBounds()).toEqual({ width: 6, depth: 5, centerX: 0, centerZ: 0 });
    const table = ASSET_BY_ID.get('coffee-table');
    if (!table) throw new Error('no coffee-table in catalog');
    const added = await sync.addAsset(table);
    expect(added).not.toBeNull();
    // First free grid cell clear of the centre Sofa and both walls.
    expect(added?.position).toEqual([-2.15, 0.225, -1.95]);
    expect(sync.toast()).toBeNull();
    const posted = api.addSceneObject.mock.calls[0][2] as { position: [number, number, number] };
    expect(posted.position).toEqual([-2.15, 0.225, -1.95]);
  });

  it('addAsset falls back to the default position with a toast when the room is full', async () => {
    const { api, sync } = setup(roomScene(1, 1, false));
    const sofa = ASSET_BY_ID.get('sofa');
    if (!sofa) throw new Error('no sofa in catalog');
    const added = await sync.addAsset(sofa);
    expect(added).not.toBeNull();
    expect(api.addSceneObject).toHaveBeenCalledTimes(1);
    expect(sync.toast()?.message).toContain('No free spot found');
    expect(sync.toast()?.message).toContain('check validation');
    expect(sync.toast()?.kind).toBe('error');
  });

  it('createRoom reloads the scene and remembers the room object ids', async () => {
    const { api, state, sync } = setup();
    const ok = await sync.createRoom({
      width: 6,
      depth: 5,
      height: 2.7,
      wallThickness: 0.15,
      floorMaterial: 'wood',
      wallMaterial: 'plaster',
    });
    expect(ok).toBe(true);
    expect(api.createRoom).toHaveBeenCalledTimes(1);
    expect(api.getScene).toHaveBeenCalledTimes(1);
    expect(state.roomObjectIds()).toEqual(['floor-1', 'wall-1']);
  });

  it('duplicateObject posts a copy with a new id, " copy" name, and +0.5 m X offset', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    const copy = await sync.duplicateObject(obj.id);
    expect(copy).not.toBeNull();
    expect(api.addSceneObject).toHaveBeenCalledTimes(1);
    const posted = api.addSceneObject.mock.calls[0][2] as SceneObject;
    expect(posted.id).not.toBe(obj.id);
    expect(posted.name).toBe('Box 1 copy');
    expect(posted.position).toEqual([obj.position[0] + 0.5, obj.position[1], obj.position[2]]);
    expect(state.objectCount()).toBe(2);
    expect(state.revision()).toBe(1);
    expect(sync.toast()?.message).toContain('Duplicated Box 1.');
  });

  it('duplicateObject returns null when the object is gone', async () => {
    const { api, sync } = setup();
    const copy = await sync.duplicateObject('missing-id');
    expect(copy).toBeNull();
    expect(api.addSceneObject).not.toHaveBeenCalled();
  });

  it('persistObjectPatch saves a partial patch and adopts the revision', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    await sync.persistObjectPatch(obj.id, { visible: false });
    expect(api.patchSceneObject).toHaveBeenCalledWith(
      expect.anything(),
      obj.id,
      0,
      { visible: false },
    );
    expect(state.revision()).toBe(1);
    expect(state.selectedObject()?.visible).toBe(false);
  });

  it('serializes concurrent mutations so the second sees the first revision', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    // Hold the PATCH in flight so the duplicate is issued while it is pending.
    const { observable, release } = deferredPatch();
    api.patchSceneObject.mockImplementationOnce(() => observable);
    const patchP = sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    const dupP = sync.duplicateObject(obj.id);
    await new Promise((r) => setTimeout(r, 0));
    // The duplicate must wait: no POST while the PATCH is still in flight.
    expect(api.addSceneObject).not.toHaveBeenCalled();
    release(patchedBox(obj.id, [1, 2, 3]));
    await patchP;
    const copy = await dupP;
    expect(copy).not.toBeNull();
    expect(api.addSceneObject).toHaveBeenCalledTimes(1);
    // The duplicate carried the revision adopted from the PATCH, not the stale 0.
    expect(api.addSceneObject.mock.calls[0][1]).toBe(1);
    expect(state.revision()).toBe(2);
    // The copy was built from the patched object, not the pre-patch one.
    const posted = api.addSceneObject.mock.calls[0][2] as SceneObject;
    expect(posted.position).toEqual([1.5, 2, 3]);
  });

  it('saveScene waits behind a queued mutation and sends the fresh revision', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    const { observable, release } = deferredPatch();
    api.patchSceneObject.mockImplementationOnce(() => observable);
    const patchP = sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    const saveP = sync.saveScene();
    await new Promise((r) => setTimeout(r, 0));
    expect(api.saveScene).not.toHaveBeenCalled();
    release(patchedBox(obj.id, [1, 2, 3]));
    await patchP;
    await saveP;
    expect(api.saveScene).toHaveBeenCalledTimes(1);
    expect((api.saveScene.mock.calls[0][1] as Scene).revision).toBe(1);
  });

  it('a non-stale 409 surfaces the server message and does NOT reload', async () => {
    const { api, state, sync } = setup();
    const obj = state.addObject('box');
    api.patchSceneObject.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { code: 'AGENT_RUN_ACTIVE', message: 'An agent run is active — manual edits are paused.' },
          }),
      ),
    );
    await sync.persistObjectPatch(obj.id, { visible: false });
    expect(api.getScene).not.toHaveBeenCalled();
    expect(sync.toast()?.message).toBe('An agent run is active — manual edits are paused.');
    expect(sync.toast()?.kind).toBe('error');
    expect(state.revision()).toBe(0);
  });
});

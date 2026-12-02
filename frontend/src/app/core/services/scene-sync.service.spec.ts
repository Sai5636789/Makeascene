import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it, vi } from 'vitest';
import { of, throwError } from 'rxjs';
import { SceneSyncService } from './scene-sync.service';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { ASSET_BY_ID } from '../assets/asset-catalog';
import { newEmptyScene, Scene } from '../models/scene';

function conflict(): HttpErrorResponse {
  return new HttpErrorResponse({ status: 409, statusText: 'Conflict', error: { currentRevision: 5 } });
}

function setup() {
  const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Test Scene');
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

  it('addAsset surfaces a 400 as an error toast and adds nothing', async () => {
    const { api, state, sync } = setup();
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
});

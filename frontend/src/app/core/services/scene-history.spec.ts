import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it, vi } from 'vitest';
import { of, throwError } from 'rxjs';
import { SceneSyncService } from './scene-sync.service';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { newEmptyScene, Scene } from '../models/scene';

/**
 * Undo/redo history tests. The mock backend simulates the real
 * append-only version store: every successful mutation unshifts a new
 * version row, and a restore appends a NEW row (the restored state is
 * never rewritten into the old row).
 */
function setup() {
  const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Test Scene');
  scene.revision = 2;
  let nextVersion = 3;
  const serverVersions: { id: string; sceneId: string; revision: number; objectCount: number; createdAt: string }[] = [
    { id: 'v2', sceneId: scene.sceneId, revision: 2, objectCount: 0, createdAt: '2026-11-30T10:02:00Z' },
    { id: 'v1', sceneId: scene.sceneId, revision: 1, objectCount: 0, createdAt: '2026-11-30T10:01:00Z' },
    { id: 'v0', sceneId: scene.sceneId, revision: 0, objectCount: 0, createdAt: '2026-11-30T10:00:00Z' },
  ];
  const api = {
    getScene: vi.fn(() => of({ ...scene, revision: 5 })),
    listVersions: vi.fn(() => of([...serverVersions])),
    restoreVersion: vi.fn((_sceneId: string, _versionId: string, rev: number) => {
      const row = {
        id: `v${nextVersion++}`,
        sceneId: scene.sceneId,
        revision: rev + 1,
        objectCount: 0,
        createdAt: '2026-11-30T10:03:00Z',
      };
      serverVersions.unshift(row);
      return of({ ...scene, revision: rev + 1 });
    }),
    addSceneObject: vi.fn((_sceneId: string, rev: number, object: unknown) => {
      serverVersions.unshift({
        id: `v${nextVersion++}`,
        sceneId: scene.sceneId,
        revision: rev + 1,
        objectCount: 0,
        createdAt: '2026-11-30T10:03:00Z',
      });
      return of({ object, revision: rev + 1 });
    }),
    patchSceneObject: vi.fn((_sceneId: string, id: string, rev: number, patch: Record<string, unknown>) => {
      serverVersions.unshift({
        id: `v${nextVersion++}`,
        sceneId: scene.sceneId,
        revision: rev + 1,
        objectCount: 0,
        createdAt: '2026-11-30T10:03:00Z',
      });
      return of({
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
      });
    }),
    deleteSceneObject: vi.fn((_sceneId: string, _id: string, rev: number) => of({ revision: rev + 1 })),
    createRoom: vi.fn(() => of({ objectIds: [], room: {}, revision: 3 })),
    saveScene: vi.fn((_projectId: string, s: Scene) => of(s)),
    validateScene: vi.fn(() => of({ status: 'VALID', issues: [], suggestions: [] })),
  };
  TestBed.configureTestingModule({
    providers: [{ provide: ApiService, useValue: api }],
  });
  const state = TestBed.inject(SceneStateService);
  state.loadScene(scene);
  const sync = TestBed.inject(SceneSyncService);
  sync.setContext('project-1', scene.sceneId);
  return { api, state, sync, scene, serverVersions };
}

describe('SceneSyncService undo/redo history', () => {
  it('seeds the past stack from the versions list, newest first minus the current row', async () => {
    const { sync } = setup();
    await sync.initHistory();
    expect(sync.historyReady()).toBe(true);
    expect(sync.historyPast()).toEqual(['v0', 'v1']);
    expect(sync.historyFuture()).toEqual([]);
    expect(sync.canUndo()).toBe(true);
    expect(sync.canRedo()).toBe(false);
  });

  it('undo restores the previous version id with the current revision and enables redo', async () => {
    const { api, state, sync } = setup();
    await sync.initHistory();
    await sync.undo();
    expect(api.restoreVersion).toHaveBeenCalledTimes(1);
    expect(api.restoreVersion).toHaveBeenCalledWith(expect.anything(), 'v1', 2);
    // The restore created a new revision (append-only, never a rewrite).
    expect(state.revision()).toBe(3);
    expect(sync.historyPast()).toEqual(['v0']);
    expect(sync.historyFuture()).toEqual(['v2']);
    expect(sync.canUndo()).toBe(true);
    expect(sync.canRedo()).toBe(true);
    expect(sync.toast()?.message).toContain('Undid');
  });

  it('undo twice then redo twice walks the stacks by version id', async () => {
    const { api, sync } = setup();
    await sync.initHistory();
    await sync.undo(); // restore v1 -> new row v3 (rev 3)
    await sync.undo(); // restore v0 -> new row v4 (rev 4)
    expect(api.restoreVersion).toHaveBeenCalledTimes(2);
    expect(api.restoreVersion).toHaveBeenNthCalledWith(2, expect.anything(), 'v0', 3);
    expect(sync.canUndo()).toBe(false);
    expect(sync.canRedo()).toBe(true);
    await sync.redo(); // restore v3 (the state after the first undo) -> v5
    expect(api.restoreVersion).toHaveBeenNthCalledWith(3, expect.anything(), 'v3', 4);
    expect(sync.canUndo()).toBe(true);
    expect(sync.canRedo()).toBe(true);
    await sync.redo(); // restore v2 (the originally undone-from version) -> v6
    expect(api.restoreVersion).toHaveBeenNthCalledWith(4, expect.anything(), 'v2', 5);
    expect(sync.canUndo()).toBe(true);
    expect(sync.canRedo()).toBe(false);
    // v0/v1 were consumed as undo targets; the past now holds only the
    // versions the redos started from (v4, v5).
    expect(sync.historyPast()).toEqual(['v4', 'v5']);
    expect(sync.historyFuture()).toEqual([]);
  });

  it('undo with an empty past stack does nothing', async () => {
    const { api, sync } = setup();
    await sync.initHistory();
    await sync.undo();
    await sync.undo();
    expect(sync.canUndo()).toBe(false);
    const calls = api.restoreVersion.mock.calls.length;
    await sync.undo();
    expect(api.restoreVersion.mock.calls.length).toBe(calls);
  });

  it('redo with an empty future stack does nothing', async () => {
    const { api, sync } = setup();
    await sync.initHistory();
    await sync.redo();
    expect(api.restoreVersion).not.toHaveBeenCalled();
  });

  it('a successful edit makes the pre-edit version undoable and clears redo', async () => {
    const { state, sync } = setup();
    await sync.initHistory();
    await sync.undo(); // past [v0], future [v2]
    expect(sync.canRedo()).toBe(true);
    const obj = state.addObject('box');
    await sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    // The edit started from v3 (the undo's new row): it is now undoable,
    // and the redo stack is orphaned by the new edit.
    expect(sync.historyFuture()).toEqual([]);
    expect(sync.canRedo()).toBe(false);
    expect(sync.historyPast()).toEqual(['v0', 'v3']);
    expect(sync.canUndo()).toBe(true);
  });

  it('a failed edit does not touch the stacks', async () => {
    const { api, state, sync } = setup();
    await sync.initHistory();
    api.patchSceneObject.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Bad dimensions.' },
          }),
      ),
    );
    const obj = state.addObject('box');
    await sync.persistTransform(obj.id, [1, 2, 3], [0, 0, 0], [1, 1, 1]);
    expect(sync.historyPast()).toEqual(['v0', 'v1']);
    expect(sync.historyFuture()).toEqual([]);
  });

  it('undo blocked by an active agent run surfaces the server message and keeps the stack', async () => {
    const { api, state, sync } = setup();
    await sync.initHistory();
    api.restoreVersion.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: {
              code: 'ACTIVE_AGENT_RUN',
              message: 'Scene is being edited by active agent run run-1; human edits are blocked.',
            },
          }),
      ),
    );
    await sync.undo();
    expect(sync.toast()?.message).toContain('active agent run');
    expect(sync.toast()?.kind).toBe('error');
    expect(state.revision()).toBe(2);
    // The popped target is restored: the stack is unchanged by a failed undo.
    expect(sync.historyPast()).toEqual(['v0', 'v1']);
    expect(sync.canUndo()).toBe(true);
    expect(api.getScene).not.toHaveBeenCalled();
  });

  it('undo on a stale revision reloads and re-seeds the history', async () => {
    const { api, sync } = setup();
    await sync.initHistory();
    api.restoreVersion.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { code: 'STALE_REVISION', currentRevision: 9 },
          }),
      ),
    );
    await sync.undo();
    expect(api.getScene).toHaveBeenCalledTimes(1);
    expect(sync.toast()?.message).toContain('reloaded latest revision');
    // Re-seeded from the (unchanged) server list.
    expect(sync.historyPast()).toEqual(['v0', 'v1']);
    expect(sync.canUndo()).toBe(true);
  });

  it('a single version means nothing to undo', async () => {
    const { api, sync } = setup();
    api.listVersions.mockImplementationOnce(() =>
      of([
        { id: 'v0', sceneId: '00000000-0000-4000-8000-000000000001', revision: 0, objectCount: 0, createdAt: '2026-11-30T10:00:00Z' },
      ]),
    );
    await sync.initHistory();
    expect(sync.historyReady()).toBe(true);
    expect(sync.canUndo()).toBe(false);
    expect(sync.canRedo()).toBe(false);
  });

  it('a failed versions list leaves history not ready and undo disabled', async () => {
    const { api, sync } = setup();
    api.listVersions.mockImplementationOnce(() => throwError(() => new Error('network down')));
    await sync.initHistory();
    expect(sync.historyReady()).toBe(false);
    expect(sync.canUndo()).toBe(false);
    await sync.undo();
    expect(api.restoreVersion).not.toHaveBeenCalled();
  });

  it('clearHistory drops the stacks (scene change / teardown)', async () => {
    const { api, sync } = setup();
    await sync.initHistory();
    expect(sync.canUndo()).toBe(true);
    sync.clearHistory();
    expect(sync.historyPast()).toEqual([]);
    expect(sync.historyFuture()).toEqual([]);
    expect(sync.canUndo()).toBe(false);
    await sync.undo();
    expect(api.restoreVersion).not.toHaveBeenCalled();
  });
});

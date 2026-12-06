import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { describe, expect, it, vi, beforeEach, afterEach } from 'vitest';
import { of, throwError } from 'rxjs';
import { SceneExportService, sceneDownloadName } from './scene-export.service';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { SceneSyncService } from './scene-sync.service';
import { newEmptyScene, Scene } from '../models/scene';

function setup() {
  const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Test Scene');
  scene.revision = 2;
  const imported = { ...newEmptyScene(scene.sceneId, 'Imported Scene'), revision: 3 };
  const api = {
    importScene: vi.fn((_sceneId: string, _doc: unknown) => of(imported)),
    getScene: vi.fn(() => of(scene)),
    listVersions: vi.fn(() => of([])),
  };
  TestBed.configureTestingModule({
    providers: [
      { provide: ApiService, useValue: api },
      // The export service only needs the sync service's scene id and
      // its mutation queue (import runs through it like any other edit).
      { provide: SceneSyncService, useValue: { getSceneId: () => scene.sceneId, showToast: vi.fn(), runMutation: (work: () => Promise<unknown>) => work() } },
    ],
  });
  const state = TestBed.inject(SceneStateService);
  state.loadScene(scene);
  const svc = TestBed.inject(SceneExportService);
  return { api, state, svc, scene, imported };
}

describe('SceneExportService', () => {
  let createObjectUrlSpy: ReturnType<typeof vi.spyOn>;

  beforeEach(() => {
    createObjectUrlSpy = vi.spyOn(URL, 'createObjectURL').mockReturnValue('blob:fake-url');
    vi.spyOn(URL, 'revokeObjectURL').mockImplementation(() => undefined);
  });

  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('builds a safe download filename from the scene name and revision', () => {
    const scene = { ...newEmptyScene('id', 'My Living Room!'), revision: 4 } as Scene;
    expect(sceneDownloadName(scene, 'json')).toBe('My-Living-Room-rev4.json');
    expect(sceneDownloadName(scene, 'png')).toBe('My-Living-Room-rev4.png');
    expect(sceneDownloadName(scene, 'glb')).toBe('My-Living-Room-rev4.glb');
  });

  it('exportSceneJson downloads the scene document as formatted JSON', async () => {
    const { svc, scene } = setup();
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    svc.exportSceneJson(scene);
    expect(createObjectUrlSpy).toHaveBeenCalledTimes(1);
    const blob = createObjectUrlSpy.mock.calls[0][0] as Blob;
    expect(blob.type).toBe('application/json');
    expect(await blob.text()).toContain('"name": "Test Scene"');
    expect(clickSpy).toHaveBeenCalledTimes(1);
    clickSpy.mockRestore();
  });

  it('downloadBlob sets the filename on the anchor', () => {
    const { svc } = setup();
    const clickSpy = vi.spyOn(HTMLAnchorElement.prototype, 'click').mockImplementation(() => undefined);
    const appendSpy = vi.spyOn(document.body, 'appendChild');
    svc.downloadBlob(new Blob(['x'], { type: 'text/plain' }), 'hello.txt');
    const anchor = appendSpy.mock.calls[appendSpy.mock.calls.length - 1][0] as HTMLAnchorElement;
    expect(anchor.download).toBe('hello.txt');
    expect(anchor.href).toBe('blob:fake-url');
    expect(clickSpy).toHaveBeenCalledTimes(1);
    clickSpy.mockRestore();
    appendSpy.mockRestore();
  });

  it('importSceneFile posts the parsed document with ?expectedRevision= and loads the returned scene', async () => {
    const { api, state, svc, scene } = setup();
    const doc = { ...scene, name: 'Imported Scene' };
    const file = new File([JSON.stringify(doc)], 'scene.json', { type: 'application/json' });
    const result = await svc.importSceneFile(file);
    expect(api.importScene).toHaveBeenCalledTimes(1);
    expect(api.importScene).toHaveBeenCalledWith(scene.sceneId, doc, 2);
    expect(result.name).toBe('Imported Scene');
    expect(state.scene()?.name).toBe('Imported Scene');
    expect(state.revision()).toBe(3);
  });

  it('importSceneFile rejects malformed JSON without calling the backend', async () => {
    const { api, svc } = setup();
    const file = new File(['{not json'], 'broken.json', { type: 'application/json' });
    await expect(svc.importSceneFile(file)).rejects.toThrow('not valid JSON');
    expect(api.importScene).not.toHaveBeenCalled();
  });

  it('importSceneFile rejects a non-object document without calling the backend', async () => {
    const { api, svc } = setup();
    const file = new File(['[1, 2, 3]'], 'array.json', { type: 'application/json' });
    await expect(svc.importSceneFile(file)).rejects.toThrow('not a scene document');
    expect(api.importScene).not.toHaveBeenCalled();
  });

  it('importSceneFile shows the backend 400 message verbatim and leaves the scene untouched', async () => {
    const { api, state, svc } = setup();
    api.importScene.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 400,
            error: { message: 'Scene import failed spatial validation: COLLISION: Objects overlap.' },
          }),
      ),
    );
    const file = new File([JSON.stringify({ sceneId: 'x', objects: [] })], 'bad.json', {
      type: 'application/json',
    });
    await expect(svc.importSceneFile(file)).rejects.toThrow(
      'Scene import failed spatial validation: COLLISION: Objects overlap.',
    );
    expect(state.scene()?.name).toBe('Test Scene');
    expect(state.revision()).toBe(2);
  });

  it('importSceneFile shows the backend 409 message verbatim', async () => {
    const { api, svc } = setup();
    api.importScene.mockImplementationOnce(() =>
      throwError(
        () =>
          new HttpErrorResponse({
            status: 409,
            error: { code: 'STALE_REVISION', message: 'Stale revision: current revision is 5.', currentRevision: 5 },
          }),
      ),
    );
    const file = new File([JSON.stringify({ sceneId: 'x', objects: [] })], 'scene.json', {
      type: 'application/json',
    });
    await expect(svc.importSceneFile(file)).rejects.toThrow('Stale revision: current revision is 5.');
  });

  it('importSceneFile reports a 404 as the scene not being found', async () => {
    const { api, svc } = setup();
    api.importScene.mockImplementationOnce(() =>
      throwError(() => new HttpErrorResponse({ status: 404, error: { message: 'Scene not found' } })),
    );
    const file = new File([JSON.stringify({ sceneId: 'x', objects: [] })], 'scene.json', {
      type: 'application/json',
    });
    await expect(svc.importSceneFile(file)).rejects.toThrow('not found on the server');
  });
});

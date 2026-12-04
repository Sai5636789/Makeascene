import { inject, Injectable, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import {
  ApiService,
  RoomRequest,
  ServerValidationResult,
} from './api.service';
import { createObjectId, newAssetObject, SceneStateService } from './scene-state.service';
import { AssetDefinition } from '../assets/asset-catalog';
import { findFreeSpawnPosition } from '../utils/spatial-placement';
import { Scene, SceneObject, Vec3 } from '../models/scene';

export interface Toast {
  message: string;
  kind: 'info' | 'error';
}

const STALE_TOAST = 'Scene changed elsewhere — reloaded latest revision';
const NO_FREE_SPOT_TOAST = 'No free spot found — placed at the default position, check validation';

/**
 * Owns every incremental server mutation (add/patch/delete object, create
 * room, validate) so the editor, library, and viewport share one revision
 * discipline:
 *
 * - Every mutation sends the current expectedRevision; on success the
 *   local revision is adopted from the response.
 * - On 409 (stale revision) the authoritative scene is reloaded from GET
 *   and the user is told — add-asset retries once after the reload.
 * - On 400 the server message is shown; on network failure the user is
 *   told the backend is unreachable. Nothing fails silently.
 *
 * The full-document Save button goes through the same queue (saveScene).
 */
@Injectable({ providedIn: 'root' })
export class SceneSyncService {
  private readonly api = inject(ApiService);
  private readonly state = inject(SceneStateService);

  private readonly toastSignal = signal<Toast | null>(null);
  readonly toast = this.toastSignal.asReadonly();

  private projectId = '';
  private sceneId = '';
  private toastTimer: ReturnType<typeof setTimeout> | null = null;

  /**
   * Serial mutation queue: scene mutations (add/patch/delete/duplicate,
   * room, save) run strictly one at a time, each reading the current
   * revision only when it starts. Without this, two mutations fired in
   * the same tick — e.g. a properties-panel change event on blur racing
   * a Duplicate click — both carried the same expectedRevision; one won
   * and the other got a 409, or a 500 when both passed the stale check
   * and collided on the scene_versions unique key. Reads (reloadScene)
   * stay outside the queue so a 409 handler running inside a queued
   * mutation cannot deadlock waiting on itself.
   */
  private mutationQueue: Promise<unknown> = Promise.resolve();

  private enqueue<T>(work: () => Promise<T>): Promise<T> {
    const run = this.mutationQueue.then(work, work);
    this.mutationQueue = run.then(
      () => undefined,
      () => undefined,
    );
    return run;
  }

  setContext(projectId: string, sceneId: string): void {
    this.projectId = projectId;
    this.sceneId = sceneId;
  }

  /** Project the sync context belongs to (used for the realtime subscription). */
  getProjectId(): string {
    return this.projectId;
  }

  showToast(message: string, kind: 'info' | 'error' = 'info'): void {
    if (this.toastTimer) clearTimeout(this.toastTimer);
    this.toastSignal.set({ message, kind });
    this.toastTimer = setTimeout(() => this.toastSignal.set(null), 8000);
  }

  dismissToast(): void {
    if (this.toastTimer) clearTimeout(this.toastTimer);
    this.toastSignal.set(null);
  }

  /** Reload the authoritative scene from GET and replace local state. */
  async reloadScene(): Promise<void> {
    if (!this.projectId || !this.sceneId) return;
    const scene = await firstValueFrom(this.api.getScene(this.projectId, this.sceneId));
    this.state.loadScene(scene);
  }

  /**
   * Add a catalog asset at the first free grid position (no overlap with
   * existing furniture), falling back to the default position with a
   * toast when the room is full. On 409, reloads, re-scans against the
   * reloaded scene, and retries once.
   */
  async addAsset(asset: AssetDefinition): Promise<SceneObject | null> {
    return this.enqueue(() => this.doAddAsset(asset));
  }

  private async doAddAsset(asset: AssetDefinition): Promise<SceneObject | null> {
    const scene = this.state.scene();
    if (!scene) {
      this.showToast('No scene loaded — cannot add the asset.', 'error');
      return null;
    }
    const object = newAssetObject(asset, this.spawnPositionFor(asset));
    try {
      const res = await firstValueFrom(
        this.api.addSceneObject(this.sceneId, this.state.revision(), object),
      );
      this.state.upsertObject(res.object);
      this.state.applyServerRevision(res.revision);
      return res.object;
    } catch (err) {
      if (this.isConflict(err)) {
        const rejection = this.rejectionMessage(err as HttpErrorResponse);
        if (rejection) {
          this.showToast(rejection, 'error');
          return null;
        }
        await this.reloadScene();
        // The scene may have changed under us: re-scan for a free spot
        // against the reloaded objects before retrying once.
        object.position = this.spawnPositionFor(asset);
        try {
          const retry = await firstValueFrom(
            this.api.addSceneObject(this.sceneId, this.state.revision(), object),
          );
          this.state.upsertObject(retry.object);
          this.state.applyServerRevision(retry.revision);
          return retry.object;
        } catch (retryErr) {
          this.showToast(this.describeError(retryErr, 'Could not add the asset.'), 'error');
          return null;
        }
      }
      this.showToast(this.describeError(err, 'Could not add the asset.'), 'error');
      return null;
    }
  }

  /**
   * Persist a finished transform (drag end) via PATCH. Called only when a
   * drag finishes — never on every mousemove. On a stale 409, reloads the
   * authoritative scene and tells the user; on any other 409 (e.g. the
   * backend rejecting a mutation while an agent run is active) the
   * server's message is shown instead.
   */
  async persistTransform(id: string, position: Vec3, rotation: Vec3, scale: Vec3): Promise<void> {
    return this.enqueue(() => this.doPersistTransform(id, position, rotation, scale));
  }

  private async doPersistTransform(
    id: string,
    position: Vec3,
    rotation: Vec3,
    scale: Vec3,
  ): Promise<void> {
    try {
      const res = await firstValueFrom(
        this.api.patchSceneObject(this.sceneId, id, this.state.revision(), {
          position,
          rotation,
          scale,
        }),
      );
      this.state.upsertObject(res.object);
      this.state.applyServerRevision(res.revision);
    } catch (err) {
      if (await this.handleConflict(err)) return;
      this.showToast(this.describeError(err, 'Could not save the move.'), 'error');
    }
  }

  /**
   * Persist one partial object patch (rename, visibility, material,
   * dimensions, …) via PATCH with the current expectedRevision. The
   * properties panel and hierarchy use this so edits reach the server
   * immediately instead of waiting for a full-document Save.
   */
  async persistObjectPatch(id: string, patch: Partial<SceneObject>): Promise<void> {
    return this.enqueue(() => this.doPersistObjectPatch(id, patch));
  }

  private async doPersistObjectPatch(id: string, patch: Partial<SceneObject>): Promise<void> {
    try {
      const res = await firstValueFrom(
        this.api.patchSceneObject(this.sceneId, id, this.state.revision(), patch),
      );
      this.state.upsertObject(res.object);
      this.state.applyServerRevision(res.revision);
    } catch (err) {
      if (await this.handleConflict(err)) return;
      this.showToast(this.describeError(err, 'Could not save the change.'), 'error');
    }
  }

  /**
   * Duplicate one object: a server-side copy (new id, "<name> copy",
   * nudged +0.5 m in X so it does not stack on the original) via POST
   * .../objects with the current expectedRevision.
   */
  async duplicateObject(id: string): Promise<SceneObject | null> {
    return this.enqueue(() => this.doDuplicateObject(id));
  }

  private async doDuplicateObject(id: string): Promise<SceneObject | null> {
    const source = this.state.scene()?.objects.find((o) => o.id === id);
    if (!source) {
      this.showToast('Could not duplicate — the object was not found.', 'error');
      return null;
    }
    const copy: SceneObject = {
      ...structuredClone(source),
      id: createObjectId(),
      name: `${source.name} copy`,
      position: [source.position[0] + 0.5, source.position[1], source.position[2]],
    };
    try {
      const res = await firstValueFrom(
        this.api.addSceneObject(this.sceneId, this.state.revision(), copy),
      );
      this.state.upsertObject(res.object);
      this.state.applyServerRevision(res.revision);
      this.showToast(`Duplicated ${source.name}.`);
      return res.object;
    } catch (err) {
      if (await this.handleConflict(err)) return null;
      this.showToast(this.describeError(err, 'Could not duplicate the object.'), 'error');
      return null;
    }
  }

  /** Delete one object via DELETE. On 409, see persistTransform. */
  async deleteObject(id: string): Promise<void> {
    return this.enqueue(() => this.doDeleteObject(id));
  }

  private async doDeleteObject(id: string): Promise<void> {
    try {
      const res = await firstValueFrom(
        this.api.deleteSceneObject(this.sceneId, id, this.state.revision()),
      );
      this.state.deleteObject(id);
      this.state.applyServerRevision(res.revision);
    } catch (err) {
      if (await this.handleConflict(err)) return;
      this.showToast(this.describeError(err, 'Could not delete the object.'), 'error');
    }
  }

  /**
   * Create a room via POST .../room, then reload the scene so the floor
   * and wall objects render from the authoritative document.
   */
  async createRoom(req: Omit<RoomRequest, 'expectedRevision'>): Promise<boolean> {
    return this.enqueue(() => this.doCreateRoom(req));
  }

  private async doCreateRoom(req: Omit<RoomRequest, 'expectedRevision'>): Promise<boolean> {
    try {
      const res = await firstValueFrom(
        this.api.createRoom(this.sceneId, { ...req, expectedRevision: this.state.revision() }),
      );
      await this.reloadScene();
      this.state.setRoomObjectIds(this.sceneId, res.objectIds);
      this.showToast('Room created.');
      return true;
    } catch (err) {
      this.showToast(this.describeError(err, 'Could not create the room.'), 'error');
      return false;
    }
  }

  /**
   * Replace an existing room: delete the old room objects one at a time
   * (one revision per step), then create the new room.
   */
  async replaceRoom(req: Omit<RoomRequest, 'expectedRevision'>): Promise<boolean> {
    return this.enqueue(() => this.doReplaceRoom(req));
  }

  private async doReplaceRoom(req: Omit<RoomRequest, 'expectedRevision'>): Promise<boolean> {
    const oldIds = [...this.state.roomObjectIds()];
    for (const id of oldIds) {
      try {
        const res = await firstValueFrom(
          this.api.deleteSceneObject(this.sceneId, id, this.state.revision()),
        );
        this.state.deleteObject(id);
        this.state.applyServerRevision(res.revision);
      } catch (err) {
        if (await this.handleConflict(err)) return false;
        this.showToast(this.describeError(err, 'Could not remove the old room.'), 'error');
        return false;
      }
    }
    this.state.clearRoomObjectIds(this.sceneId);
    return this.doCreateRoom(req);
  }

  /**
   * Full-document Save (PUT) through the same serial queue, so a Save
   * click can never race an in-flight incremental mutation: the PUT
   * body is built from the local scene only when it starts, after any
   * queued mutation has adopted its revision.
   */
  saveScene(): Promise<Scene> {
    return this.enqueue(async () => {
      const scene = this.state.scene();
      if (!scene) throw new Error('No scene loaded — cannot save.');
      return firstValueFrom(this.api.saveScene(this.projectId, scene));
    });
  }

  /** POST .../validate; the caller renders the result (status/issues/suggestions). */
  validate(): Promise<ServerValidationResult> {
    return firstValueFrom(this.api.validateScene(this.sceneId));
  }

  /**
   * Apply a backend placement suggestion: move the object to the suggested
   * position via PATCH. On 409, reloads and tells the user.
   */
  async applySuggestedPosition(objectId: string, position: Vec3): Promise<void> {
    return this.enqueue(() => this.doApplySuggestedPosition(objectId, position));
  }

  private async doApplySuggestedPosition(objectId: string, position: Vec3): Promise<void> {
    try {
      const res = await firstValueFrom(
        this.api.patchSceneObject(this.sceneId, objectId, this.state.revision(), { position }),
      );
      this.state.upsertObject(res.object);
      this.state.applyServerRevision(res.revision);
      this.showToast('Suggested placement applied.');
    } catch (err) {
      if (await this.handleConflict(err)) return;
      this.showToast(this.describeError(err, 'Could not apply the suggestion.'), 'error');
    }
  }

  /**
   * Spawn position for a new asset: the first grid position that does not
   * collide with existing furniture (or walls). When no free position
   * exists, the legacy default position, with a toast telling the user
   * the scene may need a validation check.
   */
  private spawnPositionFor(asset: AssetDefinition): Vec3 {
    const free = findFreeSpawnPosition(asset, this.state.objects(), this.state.roomBounds());
    if (free) return free;
    this.showToast(NO_FREE_SPOT_TOAST, 'error');
    return this.defaultPositionFor(asset);
  }

  /** Legacy room center with a stagger so consecutive adds do not stack exactly. */
  private defaultPositionFor(asset: AssetDefinition): Vec3 {
    const bounds = this.state.roomBounds();
    const n = this.state.objectCount();
    const offset = ((n % 5) - 2) * 0.7;
    const cx = bounds ? bounds.centerX : 0;
    const cz = bounds ? bounds.centerZ : 0;
    let x = cx + offset;
    let z = cz + (Math.floor(n / 5) % 3) * 0.8 - 0.8;
    if (bounds) {
      const margin = asset.dimensions.width / 2 + 0.2;
      x = Math.max(bounds.centerX - bounds.width / 2 + margin, Math.min(bounds.centerX + bounds.width / 2 - margin, x));
      const zMargin = asset.dimensions.depth / 2 + 0.2;
      z = Math.max(bounds.centerZ - bounds.depth / 2 + zMargin, Math.min(bounds.centerZ + bounds.depth / 2 - zMargin, z));
    }
    return [x, asset.dimensions.height / 2, z];
  }

  private isConflict(err: unknown): boolean {
    return err instanceof HttpErrorResponse && err.status === 409;
  }

  /**
   * The server's own message for a 409 that is NOT a stale revision —
   * e.g. the backend rejecting a mutation while an agent run is active.
   * A STALE_REVISION 409 (or a 409 with no message) returns null so the
   * caller takes the stale path (reload + stale toast) instead.
   */
  private rejectionMessage(err: HttpErrorResponse): string | null {
    const body = err.error as { code?: unknown; message?: unknown } | null;
    if (!body || typeof body !== 'object') return null;
    if (body['code'] === 'STALE_REVISION') return null;
    return typeof body['message'] === 'string' && body['message'] ? body['message'] : null;
  }

  /**
   * Handle a 409 from any mutation: stale revision → reload the
   * authoritative scene and show the stale toast; any other 409 →
   * surface the server's rejection message and do NOT reload (local
   * state is still valid — the mutation was simply refused). Returns
   * true when the error was a 409.
   */
  private async handleConflict(err: unknown): Promise<boolean> {
    if (!this.isConflict(err)) return false;
    const rejection = this.rejectionMessage(err as HttpErrorResponse);
    if (rejection) {
      this.showToast(rejection, 'error');
      return true;
    }
    await this.reloadScene();
    this.showToast(STALE_TOAST, 'error');
    return true;
  }

  private describeError(err: unknown, fallback: string): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 0) return `${fallback} Cannot reach the backend at localhost:8080.`;
      if (err.status === 400) {
        const message = (err.error as { message?: string } | null)?.message;
        return message ? `${fallback} ${message}` : `${fallback} The server rejected the request.`;
      }
      if (err.status === 404) return `${fallback} The scene or object was not found on the server.`;
      return `${fallback} The server returned an error (${err.status}).`;
    }
    return fallback;
  }
}

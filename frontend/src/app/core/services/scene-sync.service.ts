import { computed, inject, Injectable, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import {
  ApiService,
  RoomRequest,
  SceneVersionMeta,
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

  /**
   * Undo/redo history, implemented entirely through the version-restore
   * endpoint (see docs/api-contracts.md "Undo / Redo"): undo restores
   * the previous version, redo restores the version that was undone
   * from. Versions are addressed by id, never by revision number —
   * every restore creates a NEW revision, so the stack is the only
   * thing that knows which version "redo" means.
   *
   * - `historyPast`: version ids of states before the current one,
   *   oldest first; the last entry is the undo target.
   * - `historyFuture`: version ids undone from, oldest first; the last
   *   entry is the redo target.
   * - `currentVersionId`: the version id of the current revision, as
   *   last seen from GET .../versions (null until the first list).
   */
  private readonly historyPastSignal = signal<string[]>([]);
  private readonly historyFutureSignal = signal<string[]>([]);
  private readonly historyBusySignal = signal(false);
  private readonly historyReadySignal = signal(false);
  readonly historyPast = this.historyPastSignal.asReadonly();
  readonly historyFuture = this.historyFutureSignal.asReadonly();
  readonly historyBusy = this.historyBusySignal.asReadonly();
  readonly historyReady = this.historyReadySignal.asReadonly();
  readonly canUndo = computed(() => this.historyPastSignal().length > 0 && !this.historyBusySignal());
  readonly canRedo = computed(() => this.historyFutureSignal().length > 0 && !this.historyBusySignal());
  private currentVersionId: string | null = null;
  /**
   * Set while an undo/redo restore is in flight: the backend broadcasts
   * VERSION_RESTORED for our own restore, and the realtime service
   * answers it with a reload + history reseed — which would wipe the
   * just-updated stacks. The reseed is skipped once while this is set.
   * Cleared on consume, on restore failure, or after a timeout (so a
   * missed event cannot suppress reseeds forever).
   */
  private suppressNextReseed = false;
  private suppressReseedTimer: ReturnType<typeof setTimeout> | null = null;

  private projectId = '';
  private sceneId = '';
  private toastTimer: ReturnType<typeof setTimeout> | null = null;

  /**
   * Serial mutation queue: scene mutations (add/patch/delete/duplicate,
   * room, save, undo/redo) run strictly one at a time, each reading the
   * current revision only when it starts. Without this, two mutations fired in
   * the same tick — e.g. a properties-panel change event on blur racing
   * a Duplicate click — both carried the same expectedRevision; one won
   * and the other got a 409, or a 500 when both passed the stale check
   * and collided on the scene_versions unique key. Reads (reloadScene)
   * stay outside the queue so a 409 handler running inside a queued
   * mutation cannot deadlock waiting on itself.
   *
   * After a successful 'edit' mutation, the history is updated: the
   * version the edit started from becomes undoable and any redo stack
   * is cleared (a new edit orphans the undone-from states). Undo/redo
   * restores pass 'skip' — they manage the stacks themselves.
   */
  private mutationQueue: Promise<unknown> = Promise.resolve();

  private enqueue<T>(work: () => Promise<T>, history: 'edit' | 'skip' = 'edit'): Promise<T> {
    const wrapped = async (): Promise<T> => {
      const result = await work();
      if (history === 'edit') await this.recordEdit();
      return result;
    };
    const run = this.mutationQueue.then(wrapped, wrapped);
    this.mutationQueue = run.then(
      () => undefined,
      () => undefined,
    );
    return run;
  }

  /**
   * Run one-off async work through the serial mutation queue (same
   * revision discipline and history bookkeeping as the built-in
   * mutations). Used by the export service's scene import: the import
   * carries expectedRevision, so it must not race an in-flight edit.
   * The work reads the current revision only when it starts.
   */
  runMutation<T>(work: () => Promise<T>): Promise<T> {
    return this.enqueue(work, 'edit');
  }

  setContext(projectId: string, sceneId: string): void {
    this.projectId = projectId;
    this.sceneId = sceneId;
    this.clearHistory();
  }

  /** Project the sync context belongs to (used for the realtime subscription). */
  getProjectId(): string {
    return this.projectId;
  }

  /** Scene the sync context belongs to (used by the export service). */
  getSceneId(): string {
    return this.sceneId;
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
   * Reload the authoritative scene AND rebuild the undo/redo stacks
   * from the server's version list. Used when the scene changed outside
   * this client (live event, 409 reload): the stacks must reflect the
   * new history, and any redo stack is orphaned by the outside change.
   * A reload triggered by our own undo/redo restore (VERSION_RESTORED
   * echo) skips the reseed once, so the stacks the restore just
   * updated are not wiped.
   */
  async reloadSceneAndReseedHistory(): Promise<void> {
    await this.reloadScene();
    if (this.suppressNextReseed) {
      this.clearSuppressReseed();
      return;
    }
    await this.reseedHistory();
  }

  /**
   * Seed (or re-seed) the undo/redo stacks from GET .../versions
   * (newest first): the current version is the newest row, every older
   * row is undoable, and there is nothing to redo. Best-effort: a
   * failed list leaves the previous stacks alone and marks history not
   * ready, so the buttons stay disabled rather than guessing.
   */
  async initHistory(): Promise<void> {
    await this.reseedHistory();
  }

  async reseedHistory(): Promise<void> {
    if (!this.sceneId) return;
    let versions: SceneVersionMeta[];
    try {
      versions = await firstValueFrom(this.api.listVersions(this.sceneId));
    } catch {
      this.historyReadySignal.set(false);
      return;
    }
    if (versions.length === 0) {
      this.currentVersionId = null;
      this.historyPastSignal.set([]);
      this.historyFutureSignal.set([]);
      this.historyReadySignal.set(true);
      return;
    }
    this.currentVersionId = versions[0].id;
    // Past: all rows older than the current one, oldest first.
    this.historyPastSignal.set(versions.slice(1).map((v) => v.id).reverse());
    this.historyFutureSignal.set([]);
    this.historyReadySignal.set(true);
  }

  /** Drop the history stacks (scene change / editor teardown). */
  clearHistory(): void {
    this.currentVersionId = null;
    this.historyPastSignal.set([]);
    this.historyFutureSignal.set([]);
    this.historyBusySignal.set(false);
    this.historyReadySignal.set(false);
    this.clearSuppressReseed();
  }

  /**
   * A remote edit moved the revision without going through the local
   * mutation queue (live event from another tab, agent checkpoint), so
   * the current-version pointer is stale. Re-seed from the server list;
   * the redo stack is orphaned by the outside change. Best-effort and
   * never throws — the caller fires this without awaiting it.
   */
  async noteRemoteRevision(): Promise<void> {
    if (this.suppressNextReseed) return;
    try {
      await this.reseedHistory();
    } catch {
      // History stays as it was; undo/redo still address real version ids.
    }
  }

  /** Undo: restore the previous version (the top of the past stack). */
  async undo(): Promise<void> {
    if (!this.canUndo() || !this.sceneId) return;
    return this.enqueue(() => this.doRestore('undo'), 'skip');
  }

  /** Redo: restore the version that was undone from (top of the future stack). */
  async redo(): Promise<void> {
    if (!this.canRedo() || !this.sceneId) return;
    return this.enqueue(() => this.doRestore('redo'), 'skip');
  }

  private async doRestore(direction: 'undo' | 'redo'): Promise<void> {
    const stack = direction === 'undo' ? this.historyPastSignal() : this.historyFutureSignal();
    const target = stack[stack.length - 1];
    if (!target) return;
    // Pop optimistically; pushed back if the restore fails.
    if (direction === 'undo') this.historyPastSignal.update((past) => past.slice(0, -1));
    else this.historyFutureSignal.update((future) => future.slice(0, -1));
    const currentId = this.currentVersionId;
    this.historyBusySignal.set(true);
    this.suppressNextReseed = true;
    this.armSuppressReseedTimeout();
    try {
      const restored = await firstValueFrom(
        this.api.restoreVersion(this.sceneId, target, this.state.revision()),
      );
      // The version we restored FROM becomes the redo (undo) / undo (redo) target.
      if (currentId) {
        if (direction === 'undo') this.historyFutureSignal.update((future) => [...future, currentId]);
        else this.historyPastSignal.update((past) => [...past, currentId]);
      }
      this.state.loadScene(restored);
      this.currentVersionId = null;
      await this.refreshCurrentVersionId();
      this.showToast(direction === 'undo' ? 'Undid the last change.' : 'Redid the change.');
    } catch (err) {
      this.clearSuppressReseed();
      // Restore the popped target: the stack is unchanged by a failed restore.
      if (direction === 'undo') this.historyPastSignal.update((past) => [...past, target]);
      else this.historyFutureSignal.update((future) => [...future, target]);
      if (await this.handleConflict(err)) return;
      this.showToast(this.describeError(err, direction === 'undo' ? 'Could not undo.' : 'Could not redo.'), 'error');
    } finally {
      this.historyBusySignal.set(false);
    }
  }

  /**
   * After a queued 'edit' mutation: if the server's newest version id
   * moved, the edit created a new version — the version it started
   * from becomes undoable and any redo stack is cleared. If the newest
   * id did not move (the mutation failed or wrote nothing), the stacks
   * are untouched. Never throws: history must not break a mutation
   * that already succeeded.
   */
  private async recordEdit(): Promise<void> {
    if (!this.sceneId) return;
    const before = this.currentVersionId;
    await this.refreshCurrentVersionId();
    if (this.currentVersionId && this.currentVersionId !== before) {
      if (before) this.historyPastSignal.update((past) => [...past, before]);
      this.historyFutureSignal.set([]);
    }
  }

  /** Refresh currentVersionId from the newest row of GET .../versions. Never throws. */
  private async refreshCurrentVersionId(): Promise<void> {
    if (!this.sceneId) return;
    try {
      const versions = await firstValueFrom(this.api.listVersions(this.sceneId));
      if (versions.length > 0) this.currentVersionId = versions[0].id;
    } catch {
      // Leave currentVersionId as it was; the next recordEdit retries.
    }
  }

  private armSuppressReseedTimeout(): void {
    this.clearSuppressReseedTimer();
    this.suppressReseedTimer = setTimeout(() => {
      this.suppressNextReseed = false;
      this.suppressReseedTimer = null;
    }, 20000);
  }

  private clearSuppressReseed(): void {
    this.suppressNextReseed = false;
    this.clearSuppressReseedTimer();
  }

  private clearSuppressReseedTimer(): void {
    if (this.suppressReseedTimer) {
      clearTimeout(this.suppressReseedTimer);
      this.suppressReseedTimer = null;
    }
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
    await this.reloadSceneAndReseedHistory();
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

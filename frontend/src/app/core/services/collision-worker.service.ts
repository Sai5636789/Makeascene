import { Injectable } from '@angular/core';
import { SceneObject } from '../models/scene';
import { CollisionScanResult, findCollisions } from '../utils/collision-scan';
import { CollisionRequest, CollisionResponse } from '../workers/collision.worker';

/**
 * Runs the all-pairs collision scan in a Web Worker so large scenes do
 * not block the editor UI. Falls back to the identical pure function on
 * the main thread when Workers are unavailable (tests, old browsers) or
 * the worker errors — results are the same either way, only latency
 * differs.
 */
@Injectable({ providedIn: 'root' })
export class CollisionWorkerService {
  private worker: Worker | null = null;
  private nextId = 1;
  private readonly pending = new Map<
    number,
    { resolve: (r: CollisionScanResult) => void; objects: SceneObject[] }
  >();

  /** True when scans actually run off the main thread. */
  get workerActive(): boolean {
    return this.worker !== null;
  }

  scan(objects: SceneObject[]): Promise<CollisionScanResult> {
    const worker = this.ensureWorker();
    if (!worker) {
      return Promise.resolve(findCollisions(objects));
    }
    const id = this.nextId++;
    return new Promise<CollisionScanResult>((resolve) => {
      this.pending.set(id, { resolve, objects });
      const request: CollisionRequest = { id, objects };
      worker.postMessage(request);
    });
  }

  private ensureWorker(): Worker | null {
    if (this.worker) return this.worker;
    if (typeof Worker === 'undefined') return null;
    try {
      this.worker = new Worker(new URL('../workers/collision.worker', import.meta.url), {
        type: 'module',
      });
    } catch {
      return null;
    }
    this.worker.addEventListener('message', (event: MessageEvent<CollisionResponse>) => {
      const entry = this.pending.get(event.data.id);
      if (!entry) return;
      this.pending.delete(event.data.id);
      // Worker-side failure: same scan on the main thread, never a
      // silently empty result.
      entry.resolve(event.data.result ?? findCollisions(entry.objects));
    });
    this.worker.addEventListener('error', () => {
      const stuck = [...this.pending.values()];
      this.pending.clear();
      this.worker?.terminate();
      this.worker = null;
      for (const entry of stuck) entry.resolve(findCollisions(entry.objects));
    });
    return this.worker;
  }
}

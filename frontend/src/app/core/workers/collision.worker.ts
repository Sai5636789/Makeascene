/**
 * Collision scan Web Worker. The all-pairs AABB scan is O(n^2); running
 * it here keeps large scenes from janking the editor's main thread.
 * Protocol: post `{ id, objects }`, receive `{ id, result }` (or
 * `{ id, error }`). The scan itself is the shared pure function in
 * `core/utils/collision-scan`, identical to the main-thread fallback.
 */
import { SceneObject } from '../models/scene';
import { CollisionScanResult, findCollisions } from '../utils/collision-scan';

export interface CollisionRequest {
  id: number;
  objects: SceneObject[];
}

export interface CollisionResponse {
  id: number;
  result?: CollisionScanResult;
  error?: string;
}

addEventListener('message', (event: MessageEvent<CollisionRequest>) => {
  const { id, objects } = event.data;
  try {
    const response: CollisionResponse = { id, result: findCollisions(objects) };
    postMessage(response);
  } catch (err) {
    const response: CollisionResponse = {
      id,
      error: err instanceof Error ? err.message : String(err),
    };
    postMessage(response);
  }
});

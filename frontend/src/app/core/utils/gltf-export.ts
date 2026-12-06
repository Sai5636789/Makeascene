import * as THREE from 'three';
import { GLTFExporter } from 'three/addons/exporters/GLTFExporter.js';

/**
 * Export a Three.js object graph as a binary GLB (glTF 2.0). Pure
 * serialization — no renderer or WebGL needed, so it is unit-testable.
 * The caller passes a throwaway scene holding clones of the objects to
 * export (never the live editor scene, which also holds the grid,
 * lights and gizmo helper — those are not scene content).
 */
export async function exportSceneToGlb(root: THREE.Object3D): Promise<Blob> {
  const exporter = new GLTFExporter();
  const result = await exporter.parseAsync(root, { binary: true });
  if (result instanceof ArrayBuffer) {
    return new Blob([result], { type: 'model/gltf-binary' });
  }
  throw new Error('GLB export returned an unexpected result.');
}

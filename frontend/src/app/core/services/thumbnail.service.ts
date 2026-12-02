import * as THREE from 'three';
import { Injectable } from '@angular/core';
import { assetGroupSize, buildAssetGroup } from '../assets/asset-builders';

/**
 * Renders REAL thumbnails for catalog assets: each asset is rendered
 * offscreen with a shared WebGL renderer from a fixed 3/4 camera angle
 * against a neutral background, and the canvas is captured as a data URL.
 * Results are cached per asset id so each asset renders once.
 *
 * No placeholder grey boxes: when WebGL is unavailable (headless test
 * environment), generation returns null and the caller shows no image
 * rather than a fake thumbnail.
 */
@Injectable({ providedIn: 'root' })
export class ThumbnailService {
  private readonly cache = new Map<string, string>();
  private renderer: THREE.WebGLRenderer | null = null;
  private rendererFailed = false;

  /** Cached data URL, or null if not generated (or generation failed). */
  get(assetId: string): string | null {
    return this.cache.get(assetId) ?? null;
  }

  /**
   * Render the thumbnail for one asset and cache it. Returns the data URL,
   * or null when WebGL is unavailable. Safe to call repeatedly — cached
   * results are returned without re-rendering.
   */
  generate(assetId: string): string | null {
    const cached = this.cache.get(assetId);
    if (cached) return cached;
    if (this.rendererFailed) return null;
    try {
      const renderer = this.ensureRenderer();
      if (!renderer) return null;
      const group = buildAssetGroup(assetId);
      const size = assetGroupSize(group);
      const maxDim = Math.max(size.x, size.y, size.z);

      const scene = new THREE.Scene();
      scene.background = new THREE.Color('#2e3238');
      const camera = new THREE.PerspectiveCamera(40, 168 / 126, 0.1, 100);
      // Fixed 3/4 view: above, to the side, and in front of the asset.
      const dist = maxDim * 2.4 + 0.4;
      camera.position.set(dist * 0.62, dist * 0.55, dist * 0.72);
      camera.lookAt(0, 0, 0);

      const hemi = new THREE.HemisphereLight(0xffffff, 0x444455, 1.1);
      scene.add(hemi);
      const key = new THREE.DirectionalLight(0xffffff, 1.6);
      key.position.set(2, 3, 2.5);
      scene.add(key);
      const fill = new THREE.DirectionalLight(0xdfe8ff, 0.5);
      fill.position.set(-2, 1, -1.5);
      scene.add(fill);
      scene.add(group);

      renderer.render(scene, camera);
      const url = renderer.domElement.toDataURL('image/png');
      // Dispose the throwaway geometries/materials; the cached image is
      // what the library keeps.
      group.traverse((child) => {
        const mesh = child as THREE.Mesh;
        if (mesh.isMesh) {
          mesh.geometry.dispose();
          (mesh.material as THREE.Material).dispose();
        }
      });
      this.cache.set(assetId, url);
      return url;
    } catch {
      this.rendererFailed = true;
      return null;
    }
  }

  /** Generate thumbnails for every id; returns how many succeeded. */
  generateAll(assetIds: string[]): number {
    let ok = 0;
    for (const id of assetIds) {
      if (this.generate(id)) ok++;
    }
    return ok;
  }

  private ensureRenderer(): THREE.WebGLRenderer | null {
    if (this.renderer) return this.renderer;
    if (this.rendererFailed) return null;
    try {
      const canvas = document.createElement('canvas');
      const renderer = new THREE.WebGLRenderer({
        canvas,
        antialias: true,
        preserveDrawingBuffer: true,
      });
      renderer.setSize(168, 126, false);
      renderer.setPixelRatio(1);
      this.renderer = renderer;
      return renderer;
    } catch {
      this.rendererFailed = true;
      return null;
    }
  }
}

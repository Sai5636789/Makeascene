import { describe, expect, it, vi } from 'vitest';
import * as THREE from 'three';
import { exportSceneToGlb } from './gltf-export';

/**
 * jsdom ships no FileReader, but GLTFExporter reads the geometry blob
 * through one when assembling the binary GLB. Real browsers have it;
 * this stub covers the jsdom gap only (tests, never app code).
 */
class TestFileReader {
  result: ArrayBuffer | string | null = null;
  onload: (() => void) | null = null;
  onloadend: (() => void) | null = null;
  readAsArrayBuffer(blob: Blob): void {
    void blob.arrayBuffer().then((buf) => {
      this.result = buf;
      this.onload?.();
      this.onloadend?.();
    });
  }
  readAsDataURL(blob: Blob): void {
    void blob.arrayBuffer().then((buf) => {
      const bytes = new Uint8Array(buf);
      let binary = '';
      for (let i = 0; i < bytes.length; i++) binary += String.fromCharCode(bytes[i]);
      this.result = `data:application/octet-stream;base64,${btoa(binary)}`;
      this.onload?.();
      this.onloadend?.();
    });
  }
}
vi.stubGlobal('FileReader', TestFileReader);

/** Read the glTF JSON chunk out of a GLB buffer (12-byte header + chunks). */
function glbJsonChunk(buf: ArrayBuffer): Record<string, unknown> {
  const view = new DataView(buf);
  const magic = new TextDecoder().decode(new Uint8Array(buf.slice(0, 4)));
  expect(magic).toBe('glTF');
  expect(view.getUint32(4, true)).toBe(2); // glTF version 2
  const jsonLength = view.getUint32(12, true);
  const jsonType = new TextDecoder().decode(new Uint8Array(buf.slice(16, 20)));
  expect(jsonType).toBe('JSON');
  return JSON.parse(new TextDecoder().decode(new Uint8Array(buf.slice(20, 20 + jsonLength)))) as Record<
    string,
    unknown
  >;
}

describe('exportSceneToGlb', () => {
  it('exports a simple scene as a binary GLB with a mesh node', async () => {
    const scene = new THREE.Scene();
    const mesh = new THREE.Mesh(
      new THREE.BoxGeometry(1, 1, 1),
      new THREE.MeshStandardMaterial({ color: 0x8b5a2b }),
    );
    mesh.name = 'Table';
    mesh.position.set(1, 0.5, 0);
    scene.add(mesh);

    const blob = await exportSceneToGlb(scene);
    expect(blob.type).toBe('model/gltf-binary');
    const buf = await blob.arrayBuffer();
    expect(buf.byteLength).toBeGreaterThan(20);
    const json = glbJsonChunk(buf);
    expect(json['asset']).toBeDefined();
    expect(((json['asset'] as Record<string, unknown>)['version'] as string) ?? '').toBe('2.0');
    expect(Array.isArray(json['meshes']) && (json['meshes'] as unknown[]).length).toBe(1);
    expect(Array.isArray(json['nodes']) && (json['nodes'] as unknown[]).length).toBe(1);
    const node = (json['nodes'] as Record<string, unknown>[])[0];
    expect(node['name']).toBe('Table');
    // The exporter stores the transform as a column-major matrix; the
    // mesh position survives in elements 12-14.
    const matrix = node['matrix'] as number[];
    expect(matrix.slice(12, 15)).toEqual([1, 0.5, 0]);
  });

  it('exports an empty scene as a valid GLB with no meshes', async () => {
    const blob = await exportSceneToGlb(new THREE.Scene());
    const buf = await blob.arrayBuffer();
    const json = glbJsonChunk(buf);
    expect(json['asset']).toBeDefined();
    expect(json['meshes']).toBeUndefined();
  });
});

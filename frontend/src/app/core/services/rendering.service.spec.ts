import { describe, expect, it } from 'vitest';
import * as THREE from 'three';
import { RenderingService } from './rendering.service';

describe('RenderingService (geometry + transform math, no WebGL)', () => {
  it('creates a box with the schema default dimensions', () => {
    const g = RenderingService.createGeometry('box', { width: 1, height: 1, depth: 1 }) as THREE.BoxGeometry;
    expect(g).toBeInstanceOf(THREE.BoxGeometry);
    expect(g.parameters.width).toBe(1);
    expect(g.parameters.height).toBe(1);
    expect(g.parameters.depth).toBe(1);
  });

  it('creates each procedural geometry with the right parameters', () => {
    const sphere = RenderingService.createGeometry('sphere', { radius: 0.5 }) as THREE.SphereGeometry;
    expect(sphere.parameters.radius).toBe(0.5);
    const cyl = RenderingService.createGeometry('cylinder', { radiusTop: 0.5, radiusBottom: 0.5, height: 1 }) as THREE.CylinderGeometry;
    expect(cyl.parameters.height).toBe(1);
    expect(cyl.parameters.radiusTop).toBe(0.5);
    const cone = RenderingService.createGeometry('cone', { radius: 0.5, height: 1 }) as THREE.ConeGeometry;
    expect(cone.parameters.height).toBe(1);
    const plane = RenderingService.createGeometry('plane', { width: 2, height: 2 }) as THREE.PlaneGeometry;
    expect(plane.parameters.width).toBe(2);
    // Raw PlaneGeometry lies in the XY plane (normal +Z); the schema
    // rotation lays it flat. Verify the geometry itself is NOT pre-rotated:
    // its bounding box must be thin in Z, not in Y.
    plane.computeBoundingBox();
    const bb = plane.boundingBox as THREE.Box3;
    expect(bb.max.z - bb.min.z).toBeCloseTo(0, 10);
    expect(bb.max.x - bb.min.x).toBeCloseTo(2, 10);
    expect(bb.max.y - bb.min.y).toBeCloseTo(2, 10);
  });

  it('round-trips mesh transforms through the schema vec3 format', () => {
    const mesh = new THREE.Mesh(new THREE.BoxGeometry(1, 1, 1));
    RenderingService.applyTransformToMesh(mesh, [1, 2, 3], [Math.PI / 2, 0, 0], [2, 1, 0.5]);
    const t = RenderingService.meshToTransform(mesh);
    expect(t.position).toEqual([1, 2, 3]);
    expect(t.rotation[0]).toBeCloseTo(Math.PI / 2, 10);
    expect(t.scale).toEqual([2, 1, 0.5]);
    // Pivot: geometry is centered at the local origin, so the mesh position
    // IS the pivot — no offset is applied.
    expect(mesh.position.x).toBe(1);
  });

  it('converts degrees to radians and back for the properties panel', () => {
    expect(RenderingService.degreesToRadians([90, 180, 0])).toEqual([Math.PI / 2, Math.PI, 0]);
    expect(RenderingService.radiansToDegrees([Math.PI, 0, -Math.PI / 2])).toEqual([180, 0, -90]);
  });

  it('capturePng returns null when the renderer was never created', () => {
    const service = new RenderingService();
    expect(service.capturePng()).toBeNull();
  });

  it('exportGlb throws when no scene is loaded', async () => {
    const service = new RenderingService();
    await expect(service.exportGlb()).rejects.toThrow('No scene is loaded');
  });
});

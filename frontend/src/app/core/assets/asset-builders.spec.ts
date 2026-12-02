import { describe, expect, it } from 'vitest';
import * as THREE from 'three';
import { ASSET_CATALOG } from './asset-catalog';
import { assetGroupSize, buildAssetGroup } from './asset-builders';

function meshCount(group: THREE.Group): number {
  let n = 0;
  group.traverse((child) => {
    if ((child as THREE.Mesh).isMesh) n++;
  });
  return n;
}

describe('buildAssetGroup', () => {
  it('builds every catalog asset as a Group of more than one mesh', () => {
    for (const asset of ASSET_CATALOG) {
      const group = buildAssetGroup(asset.id);
      expect(group).toBeInstanceOf(THREE.Group);
      expect(group.name).toBe(asset.name);
      expect(meshCount(group)).toBeGreaterThan(1);
    }
  });

  it('matches the catalog bounding-box dimensions for every asset', () => {
    for (const asset of ASSET_CATALOG) {
      const group = buildAssetGroup(asset.id);
      const size = assetGroupSize(group);
      expect(size.x).toBeCloseTo(asset.dimensions.width, 2);
      expect(size.y).toBeCloseTo(asset.dimensions.height, 2);
      expect(size.z).toBeCloseTo(asset.dimensions.depth, 2);
    }
  });

  it('centers every asset on the pivot (bounding box centered at the origin)', () => {
    for (const asset of ASSET_CATALOG) {
      const group = buildAssetGroup(asset.id);
      const center = new THREE.Box3().setFromObject(group).getCenter(new THREE.Vector3());
      expect(center.x).toBeCloseTo(0, 2);
      expect(center.y).toBeCloseTo(0, 2);
      expect(center.z).toBeCloseTo(0, 2);
    }
  });

  it('throws for an unknown asset id', () => {
    expect(() => buildAssetGroup('not-an-asset')).toThrow('Unknown asset id');
  });

  it('builds a recognizable sofa: base, back, arms, cushions, and legs', () => {
    const sofa = buildAssetGroup('sofa');
    // 4 legs + base + back + 2 arms + 2 cushions = 10 meshes.
    expect(meshCount(sofa)).toBe(10);
  });

  it('builds a recognizable bed: frame, mattress, pillows, headboard, blanket', () => {
    const bed = buildAssetGroup('bed');
    // 4 legs + frame + mattress + headboard + 2 pillows + blanket = 10 meshes.
    expect(meshCount(bed)).toBe(10);
  });

  it('builds a bookshelf with shelves and books', () => {
    const shelf = buildAssetGroup('bookshelf');
    // Frame (2 sides + top + bottom + back) + 4 shelf boards + books.
    expect(meshCount(shelf)).toBeGreaterThan(20);
  });

  it('builds an office chair with a five-star base', () => {
    const chair = buildAssetGroup('office-chair');
    // Base disc + 5 spokes + 5 casters + pole + seat + backrest = 14 meshes.
    expect(meshCount(chair)).toBe(14);
  });
});

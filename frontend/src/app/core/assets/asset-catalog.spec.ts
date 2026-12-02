import { describe, expect, it } from 'vitest';
import {
  ASSET_CATALOG,
  ASSET_CATEGORIES,
  filterAssets,
  formatDimensions,
} from './asset-catalog';

describe('ASSET_CATALOG', () => {
  it('has exactly the 15 contracted assets with unique ids', () => {
    expect(ASSET_CATALOG).toHaveLength(15);
    const ids = ASSET_CATALOG.map((a) => a.id);
    expect(new Set(ids).size).toBe(15);
    expect(ids).toContain('sofa');
    expect(ids).toContain('television');
    expect(ids).toContain('cabinet');
  });

  it('uses only the 8 contracted categories and CC0 center-pivot metadata', () => {
    for (const a of ASSET_CATALOG) {
      expect(ASSET_CATEGORIES).toContain(a.category);
      expect(a.pivot).toBe('center');
      expect(a.license).toBe('CC0');
      expect(a.dimensions.width).toBeGreaterThan(0);
      expect(a.dimensions.height).toBeGreaterThan(0);
      expect(a.dimensions.depth).toBeGreaterThan(0);
      expect(a.name.length).toBeGreaterThan(0);
      expect(a.tags.length).toBeGreaterThan(0);
    }
  });

  it('matches the contracted dimensions for the headline assets', () => {
    const byId = new Map(ASSET_CATALOG.map((a) => [a.id, a.dimensions]));
    expect(byId.get('sofa')).toEqual({ width: 2.0, height: 0.9, depth: 0.85 });
    expect(byId.get('bed')).toEqual({ width: 2.0, height: 0.6, depth: 1.6 });
    expect(byId.get('bookshelf')).toEqual({ width: 1.0, height: 2.0, depth: 0.35 });
    expect(byId.get('television')).toEqual({ width: 1.25, height: 0.75, depth: 0.08 });
  });
});

describe('filterAssets', () => {
  it('returns everything for an empty query and All', () => {
    expect(filterAssets(ASSET_CATALOG, '', 'All')).toHaveLength(15);
  });

  it('filters by category', () => {
    const living = filterAssets(ASSET_CATALOG, '', 'Living');
    expect(living.map((a) => a.id).sort()).toEqual(
      ['armchair', 'coffee-table', 'sofa', 'television'].sort(),
    );
    expect(filterAssets(ASSET_CATALOG, '', 'Bedroom').map((a) => a.id)).toEqual(['bed']);
  });

  it('matches name, description, and tags case-insensitively', () => {
    expect(filterAssets(ASSET_CATALOG, 'SOFA', 'All').map((a) => a.id)).toEqual(['sofa']);
    expect(filterAssets(ASSET_CATALOG, 'seating', 'All').map((a) => a.id).sort()).toEqual(
      ['armchair', 'dining-chair', 'office-chair', 'sofa'].sort(),
    );
    expect(filterAssets(ASSET_CATALOG, 'wood', 'All').length).toBeGreaterThan(2);
  });

  it('combines query and category, and returns none for no match', () => {
    expect(filterAssets(ASSET_CATALOG, 'table', 'Dining').map((a) => a.id)).toEqual(['dining-table']);
    expect(filterAssets(ASSET_CATALOG, 'table', 'Bedroom')).toEqual([]);
    expect(filterAssets(ASSET_CATALOG, 'zzz-no-such-asset', 'All')).toEqual([]);
  });

  it('requires every query word to match', () => {
    expect(filterAssets(ASSET_CATALOG, 'wooden dining', 'All').map((a) => a.id).sort()).toEqual(
      ['dining-chair', 'dining-table'].sort(),
    );
  });
});

describe('formatDimensions', () => {
  it('formats meters without trailing zeros', () => {
    expect(formatDimensions({ width: 2.0, height: 0.9, depth: 0.85 })).toBe('2 × 0.9 × 0.85 m');
    expect(formatDimensions({ width: 1.25, height: 0.75, depth: 0.08 })).toBe('1.25 × 0.75 × 0.08 m');
  });
});

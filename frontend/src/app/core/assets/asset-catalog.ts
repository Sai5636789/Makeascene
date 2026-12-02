/**
 * Procedural asset catalog — the 15 library assets.
 *
 * These IDs, names, categories, and dimensions are the contract: the backend
 * serves the same list from GET /api/v1/assets. Do not rename anything here
 * without changing the backend catalog together. The frontend falls back to
 * this local copy when the assets endpoint is unreachable, so the library
 * keeps working offline; the server list wins when it loads.
 *
 * Pivot for every asset is the geometric center of its bounding box
 * (per the scene schema). All assets are procedural, CC0.
 */

export interface AssetDimensions {
  width: number;
  height: number;
  depth: number;
}

export type AssetCategory =
  | 'Living'
  | 'Dining'
  | 'Office'
  | 'Bedroom'
  | 'Lighting'
  | 'Decor'
  | 'Architecture'
  | 'Storage';

export const ASSET_CATEGORIES: AssetCategory[] = [
  'Living',
  'Dining',
  'Office',
  'Bedroom',
  'Lighting',
  'Decor',
  'Architecture',
  'Storage',
];

export interface AssetDefinition {
  id: string;
  name: string;
  category: AssetCategory;
  description: string;
  tags: string[];
  dimensions: AssetDimensions;
  /** Server-provided thumbnail URL, if any. Null until one is supplied. */
  thumbnail: string | null;
  pivot: 'center';
  license: 'CC0';
}

export const ASSET_CATALOG: AssetDefinition[] = [
  {
    id: 'sofa',
    name: 'Sofa',
    category: 'Living',
    description: 'Three-seat sofa with arms, seat cushions, and short wooden legs.',
    tags: ['sofa', 'couch', 'seating', 'living room'],
    dimensions: { width: 2.0, height: 0.9, depth: 0.85 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'armchair',
    name: 'Armchair',
    category: 'Living',
    description: 'Single upholstered armchair with cushion and wooden legs.',
    tags: ['chair', 'armchair', 'seating', 'living room'],
    dimensions: { width: 0.85, height: 0.95, depth: 0.85 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'coffee-table',
    name: 'Coffee Table',
    category: 'Living',
    description: 'Low wooden coffee table with a lower shelf.',
    tags: ['table', 'coffee', 'living room', 'wood'],
    dimensions: { width: 1.2, height: 0.45, depth: 0.6 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'dining-table',
    name: 'Dining Table',
    category: 'Dining',
    description: 'Rectangular wooden dining table for six.',
    tags: ['table', 'dining', 'wood'],
    dimensions: { width: 1.8, height: 0.75, depth: 0.9 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'dining-chair',
    name: 'Dining Chair',
    category: 'Dining',
    description: 'Wooden dining chair with a slatted backrest.',
    tags: ['chair', 'dining', 'seating', 'wood'],
    dimensions: { width: 0.45, height: 0.9, depth: 0.5 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'office-desk',
    name: 'Office Desk',
    category: 'Office',
    description: 'Work desk with side panels and a drawer unit.',
    tags: ['desk', 'office', 'work', 'wood'],
    dimensions: { width: 1.6, height: 0.75, depth: 0.8 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'office-chair',
    name: 'Office Chair',
    category: 'Office',
    description: 'Task chair with a five-star base, gas lift, seat, and backrest.',
    tags: ['chair', 'office', 'task', 'seating', 'wheels'],
    dimensions: { width: 0.6, height: 1.1, depth: 0.6 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'television',
    name: 'Television',
    category: 'Living',
    description: 'Flat-screen television on a slim stand.',
    tags: ['tv', 'television', 'screen', 'media', 'living room'],
    dimensions: { width: 1.25, height: 0.75, depth: 0.08 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'bookshelf',
    name: 'Bookshelf',
    category: 'Office',
    description: 'Tall shelving unit with four shelves of books.',
    tags: ['shelf', 'books', 'storage', 'office', 'wood'],
    dimensions: { width: 1.0, height: 2.0, depth: 0.35 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'bed',
    name: 'Bed',
    category: 'Bedroom',
    description: 'Double bed with headboard, mattress, pillows, and blanket.',
    tags: ['bed', 'bedroom', 'sleep'],
    dimensions: { width: 2.0, height: 0.6, depth: 1.6 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'floor-lamp',
    name: 'Floor Lamp',
    category: 'Lighting',
    description: 'Standing lamp with a round base, pole, and fabric shade.',
    tags: ['lamp', 'light', 'lighting', 'standing'],
    dimensions: { width: 0.4, height: 1.6, depth: 0.4 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'indoor-plant',
    name: 'Indoor Plant',
    category: 'Decor',
    description: 'Potted plant with a trunk and clustered foliage.',
    tags: ['plant', 'green', 'decor', 'pot'],
    dimensions: { width: 0.5, height: 1.0, depth: 0.5 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'window',
    name: 'Window',
    category: 'Architecture',
    description: 'Framed window with glass panes and a cross mullion.',
    tags: ['window', 'glass', 'architecture', 'wall'],
    dimensions: { width: 1.2, height: 1.4, depth: 0.1 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'door',
    name: 'Door',
    category: 'Architecture',
    description: 'Panel door with frame and handle.',
    tags: ['door', 'architecture', 'wall', 'entry'],
    dimensions: { width: 0.9, height: 2.1, depth: 0.08 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
  {
    id: 'cabinet',
    name: 'Cabinet',
    category: 'Storage',
    description: 'Tall storage cabinet with double doors and handles.',
    tags: ['cabinet', 'storage', 'doors', 'wardrobe'],
    dimensions: { width: 1.2, height: 1.8, depth: 0.5 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
  },
];

export const ASSET_BY_ID = new Map<string, AssetDefinition>(ASSET_CATALOG.map((a) => [a.id, a]));

export function assetById(id: string): AssetDefinition | undefined {
  return ASSET_BY_ID.get(id);
}

/** Human-readable dimensions, e.g. "2 × 0.9 × 0.85 m". */
export function formatDimensions(d: AssetDimensions): string {
  const n = (v: number): string => String(Number(v.toFixed(2)));
  return `${n(d.width)} × ${n(d.height)} × ${n(d.depth)} m`;
}

/**
 * Pure search/filter for the library grid. Matches name, description, and
 * tags (case-insensitive substring); category is an exact match unless
 * 'All'. Unit-tested in asset-catalog.spec.ts.
 */
export function filterAssets(
  assets: AssetDefinition[],
  query: string,
  category: AssetCategory | 'All',
): AssetDefinition[] {
  const q = query.trim().toLowerCase();
  return assets.filter((a) => {
    if (category !== 'All' && a.category !== category) return false;
    if (!q) return true;
    const haystack = `${a.name} ${a.description} ${a.tags.join(' ')}`.toLowerCase();
    return q.split(/\s+/).every((word) => haystack.includes(word));
  });
}

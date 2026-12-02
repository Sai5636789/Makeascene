import * as THREE from 'three';
import { ASSET_BY_ID, AssetDimensions } from './asset-catalog';

/**
 * Procedural geometry builders — one per catalog asset.
 *
 * Every builder returns a THREE.Group whose local origin is the pivot
 * (geometric center of the bounding box, per the scene schema) and whose
 * total extents equal the catalog dimensions for that asset, so the group
 * drops into the scene at `position` with y = height/2 standing on the
 * floor. Each asset is built from GROUPED primitives — never a single
 * box — so it reads as the object it names.
 *
 * Materials are created fresh per group (not shared) so the renderer can
 * dispose a removed object without breaking the others.
 */

type Dims = AssetDimensions;

function mat(
  color: string,
  roughness = 0.85,
  metalness = 0,
  extra: Partial<THREE.MeshStandardMaterialParameters> = {},
): THREE.MeshStandardMaterial {
  return new THREE.MeshStandardMaterial({ color, roughness, metalness, ...extra });
}

function box(
  w: number,
  h: number,
  d: number,
  material: THREE.Material,
  x: number,
  y: number,
  z: number,
): THREE.Mesh {
  const m = new THREE.Mesh(new THREE.BoxGeometry(w, h, d), material);
  m.position.set(x, y, z);
  m.castShadow = true;
  m.receiveShadow = true;
  return m;
}

function cyl(
  radiusTop: number,
  radiusBottom: number,
  h: number,
  material: THREE.Material,
  x: number,
  y: number,
  z: number,
  segments = 24,
): THREE.Mesh {
  const m = new THREE.Mesh(new THREE.CylinderGeometry(radiusTop, radiusBottom, h, segments), material);
  m.position.set(x, y, z);
  m.castShadow = true;
  m.receiveShadow = true;
  return m;
}

function sph(radius: number, material: THREE.Material, x: number, y: number, z: number): THREE.Mesh {
  const m = new THREE.Mesh(new THREE.SphereGeometry(radius, 24, 18), material);
  m.position.set(x, y, z);
  m.castShadow = true;
  m.receiveShadow = true;
  return m;
}

const FABRIC = '#6b7f99';
const FABRIC_LIGHT = '#8298b2';
const WOOD_DARK = '#4a3524';
const WOOD = '#8b5a2b';
const WOOD_LIGHT = '#a9743f';

function buildSofa({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const fabric = mat(FABRIC);
  const cushion = mat(FABRIC_LIGHT);
  const leg = mat(WOOD_DARK);
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.08, 0.12, 0.08, leg, sx * (w / 2 - 0.08), -h / 2 + 0.06, sz * (d / 2 - 0.08)));
    }
  }
  g.add(box(w, 0.3, d, fabric, 0, -h / 2 + 0.12 + 0.15, 0)); // base
  g.add(box(w, 0.48, 0.18, fabric, 0, -0.03 + 0.24, -(d / 2 - 0.09))); // back
  for (const sx of [-1, 1]) {
    g.add(box(0.18, 0.42, d, fabric, sx * (w / 2 - 0.09), -0.03 + 0.21, 0)); // arms
    g.add(box(0.78, 0.14, 0.58, cushion, sx * 0.41, 0.04, 0.07)); // seat cushions
  }
  return g;
}

function buildArmchair({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const fabric = mat(FABRIC);
  const cushion = mat(FABRIC_LIGHT);
  const leg = mat(WOOD_DARK);
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.07, 0.12, 0.07, leg, sx * (w / 2 - 0.07), -h / 2 + 0.06, sz * (d / 2 - 0.07)));
    }
  }
  g.add(box(w, 0.3, d, fabric, 0, -h / 2 + 0.12 + 0.15, 0)); // base
  g.add(box(w, 0.5, 0.16, fabric, 0, -0.025 + 0.25, -(d / 2 - 0.08))); // back
  for (const sx of [-1, 1]) {
    g.add(box(0.16, 0.4, d, fabric, sx * (w / 2 - 0.08), -0.025 + 0.2, 0)); // arms
  }
  g.add(box(0.5, 0.14, 0.6, cushion, 0, 0.045, 0.05)); // cushion
  return g;
}

function buildCoffeeTable({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD, 0.7);
  g.add(box(w, 0.06, d, wood, 0, h / 2 - 0.03, 0)); // top
  g.add(box(w - 0.16, 0.04, d - 0.16, wood, 0, -0.12, 0)); // lower shelf
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.06, 0.39, 0.06, wood, sx * (w / 2 - 0.05), -0.03, sz * (d / 2 - 0.05)));
    }
  }
  return g;
}

function buildDiningTable({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD, 0.7);
  g.add(box(w, 0.06, d, wood, 0, h / 2 - 0.03, 0)); // top
  g.add(box(w - 0.2, 0.08, d - 0.16, wood, 0, h / 2 - 0.1, 0)); // apron
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.09, 0.63, 0.09, wood, sx * (w / 2 - 0.1), -0.06, sz * (d / 2 - 0.09)));
    }
  }
  return g;
}

function buildDiningChair({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD, 0.7);
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.05, 0.42, 0.05, wood, sx * (w / 2 - 0.045), -0.24, sz * (d / 2 - 0.025)));
    }
    g.add(box(0.05, 0.45, 0.05, wood, sx * (w / 2 - 0.045), 0.225, -(d / 2 - 0.025))); // back posts
  }
  g.add(box(w, 0.06, d, wood, 0, 0, 0)); // seat
  g.add(box(w - 0.09, 0.08, 0.03, wood, 0, 0.18, -(d / 2 - 0.025))); // slats
  g.add(box(w - 0.09, 0.08, 0.03, wood, 0, 0.36, -(d / 2 - 0.025)));
  return g;
}

function buildOfficeDesk({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD_LIGHT, 0.7);
  const dark = mat(WOOD_DARK, 0.7);
  g.add(box(w, 0.05, d, wood, 0, h / 2 - 0.025, 0)); // top
  for (const sx of [-1, 1]) {
    g.add(box(0.05, 0.7, d - 0.05, wood, sx * (w / 2 - 0.025), -0.025, 0)); // side panels
  }
  g.add(box(0.5, 0.55, d - 0.1, dark, w / 2 - 0.3, -0.1, 0)); // drawer unit
  g.add(box(0.46, 0.24, 0.02, wood, w / 2 - 0.3, -0.22, d / 2 - 0.04)); // drawer fronts
  g.add(box(0.46, 0.24, 0.02, wood, w / 2 - 0.3, 0.05, d / 2 - 0.04));
  g.add(box(0.9, 0.3, 0.03, dark, -0.3, 0.1, -(d / 2 - 0.05))); // modesty panel
  return g;
}

function buildOfficeChair({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const plastic = mat('#2a2d31', 0.6, 0.2);
  const fabric = mat('#3d5a73', 0.9);
  g.add(cyl(0.3, 0.3, 0.04, plastic, 0, -h / 2 + 0.02, 0, 32)); // base disc
  for (let i = 0; i < 5; i++) {
    const spoke = box(0.56, 0.03, 0.08, plastic, 0, -h / 2 + 0.03, 0);
    spoke.rotation.y = (i * 2 * Math.PI) / 5;
    g.add(spoke);
    const a = ((i + 0.5) * 2 * Math.PI) / 5;
    g.add(sph(0.035, plastic, Math.cos(a) * 0.26, -h / 2 + 0.035, Math.sin(a) * 0.26)); // casters
  }
  g.add(cyl(0.03, 0.03, 0.5, mat('#6a7076', 0.4, 0.8), 0, -0.26, 0)); // gas lift
  g.add(box(0.55, 0.08, 0.5, fabric, 0, 0.03, 0)); // seat
  g.add(box(0.5, 0.48, 0.06, fabric, 0, 0.31, -0.22)); // backrest
  return g;
}

function buildTelevision({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const bezel = mat('#111418', 0.4, 0.3);
  const stand = mat('#2a2d31', 0.5, 0.6);
  g.add(box(0.5, 0.04, d, stand, 0, -h / 2 + 0.02, 0)); // foot
  g.add(box(0.1, 0.06, 0.03, stand, 0, -h / 2 + 0.07, 0)); // neck
  g.add(box(w, 0.66, 0.04, bezel, 0, 0.045, 0)); // screen
  const display = new THREE.Mesh(
    new THREE.PlaneGeometry(w - 0.1, 0.56),
    mat('#0a1626', 0.3, 0, { emissive: '#16324a', emissiveIntensity: 0.7 }),
  );
  display.position.set(0, 0.045, 0.021);
  g.add(display);
  return g;
}

const BOOK_COLORS = ['#a33327', '#3a6b35', '#2f5d8a', '#c08a2d', '#6b4a8a', '#7a7a72', '#274e4a'];

function buildBookshelf({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD, 0.75);
  for (const sx of [-1, 1]) {
    g.add(box(0.05, h, d, wood, sx * (w / 2 - 0.025), 0, 0)); // sides
  }
  g.add(box(w - 0.1, 0.05, d, wood, 0, h / 2 - 0.025, 0)); // top
  g.add(box(w - 0.1, 0.05, d, wood, 0, -h / 2 + 0.025, 0)); // bottom
  g.add(box(w - 0.05, h - 0.1, 0.02, mat(WOOD_DARK, 0.8), 0, 0, -(d / 2 - 0.01))); // back
  const shelfYs = [-0.6, -0.2, 0.2, 0.6];
  shelfYs.forEach((y, shelfIndex) => {
    g.add(box(w - 0.1, 0.04, d - 0.05, wood, 0, y, 0)); // shelf board
    // Books standing on this shelf: deterministic widths/heights/colors.
    let x = -(w / 2) + 0.08;
    let i = 0;
    while (x < w / 2 - 0.14) {
      const bw = 0.04 + ((shelfIndex * 3 + i) % 3) * 0.01;
      const bh = 0.2 + ((shelfIndex + i * 2) % 3) * 0.04;
      const book = box(bw, bh, d - 0.12, mat(BOOK_COLORS[(shelfIndex * 2 + i) % BOOK_COLORS.length], 0.9), x + bw / 2, y + 0.02 + bh / 2, 0.01);
      if ((shelfIndex + i) % 7 === 6) book.rotation.z = 0.12; // one leaning book
      g.add(book);
      x += bw + 0.012;
      i++;
    }
  });
  return g;
}

function buildBed({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD_DARK, 0.75);
  for (const sx of [-1, 1]) {
    for (const sz of [-1, 1]) {
      g.add(box(0.08, 0.1, 0.08, wood, sx * (w / 2 - 0.1), -h / 2 + 0.05, sz * (d / 2 - 0.1)));
    }
  }
  g.add(box(w, 0.2, d, wood, 0, -0.15, 0)); // frame
  g.add(box(w - 0.1, 0.2, d - 0.1, mat('#e8e4da', 0.95), 0, 0.05, 0)); // mattress
  g.add(box(w, 0.45, 0.08, wood, 0, 0.075, -(d / 2 - 0.04))); // headboard
  for (const sx of [-1, 1]) {
    g.add(box(0.7, 0.12, 0.45, mat('#f2f0ea', 0.95), sx * 0.45, 0.21, -0.5)); // pillows
  }
  g.add(box(w - 0.1, 0.06, 0.9, mat('#5a7a9a', 0.95), 0, 0.18, 0.3)); // blanket
  return g;
}

function buildFloorLamp({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const metal = mat('#2a2d31', 0.5, 0.6);
  g.add(cyl(0.2, 0.2, 0.04, metal, 0, -h / 2 + 0.02, 0, 32)); // base
  g.add(cyl(0.02, 0.02, 1.1, metal, 0, -0.21, 0)); // pole
  g.add(cyl(0.14, 0.19, 0.35, mat('#f5e6c8', 0.95, 0, { emissive: '#f7e8c0', emissiveIntensity: 0.35 }), 0, 0.575, 0, 32)); // shade
  g.add(sph(0.05, mat('#ffe9b0', 0.6, 0, { emissive: '#ffd76a', emissiveIntensity: 1.2 }), 0, 0.55, 0)); // bulb
  g.add(sph(0.02, metal, 0, 0.78, 0)); // finial
  return g;
}

function buildIndoorPlant({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  g.add(cyl(0.2, 0.15, 0.3, mat('#a85b32', 0.85), 0, -h / 2 + 0.15, 0, 24)); // pot
  g.add(cyl(0.18, 0.18, 0.02, mat('#3a2a1c', 1), 0, -0.21, 0, 24)); // soil
  g.add(cyl(0.03, 0.04, 0.3, mat('#5a4632', 0.9), 0, -0.05, 0)); // trunk
  const greens = ['#3d7a3a', '#4c8f45', '#35702f', '#5a9a4a'];
  const foliage: [number, number, number, number][] = [
    [0, 0.34, 0, 0.16],
    [0.11, 0.22, 0.06, 0.14],
    [-0.12, 0.24, -0.05, 0.13],
    [0.02, 0.2, -0.13, 0.12],
    [-0.05, 0.28, 0.13, 0.12],
  ];
  foliage.forEach(([x, y, z, r], i) => {
    g.add(sph(r, mat(greens[i % greens.length], 0.95), x, y, z));
  });
  return g;
}

function buildWindow({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const frame = mat('#e8e6e0', 0.6);
  for (const sx of [-1, 1]) {
    g.add(box(0.08, h, d, frame, sx * (w / 2 - 0.04), 0, 0)); // sides
  }
  g.add(box(w, 0.08, d, frame, 0, h / 2 - 0.04, 0)); // top
  g.add(box(w, 0.08, d, frame, 0, -h / 2 + 0.04, 0)); // bottom
  const glass = new THREE.Mesh(
    new THREE.PlaneGeometry(w - 0.16, h - 0.16),
    mat('#bcd8e8', 0.15, 0, { transparent: true, opacity: 0.5 }),
  );
  glass.position.set(0, 0, 0);
  g.add(glass);
  g.add(box(0.05, h - 0.16, 0.02, frame, 0, 0, 0)); // mullions
  g.add(box(w - 0.16, 0.05, 0.02, frame, 0, 0, 0));
  return g;
}

function buildDoor({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const frame = mat('#e8e6e0', 0.6);
  const wood = mat(WOOD, 0.7);
  for (const sx of [-1, 1]) {
    g.add(box(0.05, h, d, frame, sx * (w / 2 - 0.025), 0, 0)); // jambs
  }
  g.add(box(w, 0.05, d, frame, 0, h / 2 - 0.025, 0)); // header
  g.add(box(w - 0.1, h - 0.1, 0.05, wood, 0, 0, 0)); // slab
  g.add(box(w - 0.3, 0.8, 0.02, mat(WOOD_LIGHT, 0.7), 0, 0.45, 0.025)); // raised panels
  g.add(box(w - 0.3, 0.8, 0.02, mat(WOOD_LIGHT, 0.7), 0, -0.45, 0.025));
  g.add(box(0.03, 0.12, 0.015, mat('#6a7076', 0.4, 0.8), w / 2 - 0.13, 0, 0.0325)); // handle plate
  return g;
}

function buildCabinet({ width: w, height: h, depth: d }: Dims): THREE.Group {
  const g = new THREE.Group();
  const wood = mat(WOOD, 0.75);
  const dark = mat(WOOD_DARK, 0.75);
  for (const sx of [-1, 1]) {
    g.add(box(0.05, h, d - 0.03, wood, sx * (w / 2 - 0.025), 0, -0.015)); // sides
  }
  g.add(box(w - 0.1, 0.05, d - 0.03, wood, 0, h / 2 - 0.025, -0.015)); // top
  g.add(box(w - 0.1, 0.05, d - 0.03, wood, 0, -h / 2 + 0.025, -0.015)); // bottom
  g.add(box(w - 0.1, h - 0.1, 0.02, dark, 0, 0, -(d / 2 - 0.01))); // back
  g.add(box(w - 0.1, 0.04, d - 0.06, wood, 0, 0, -0.015)); // shelf
  g.add(box(w - 0.1, 0.08, d - 0.1, dark, 0, -h / 2 + 0.04, -0.02)); // toe-kick
  for (const sx of [-1, 1]) {
    g.add(box(0.56, h - 0.1, 0.03, wood, sx * 0.29, 0, 0.225)); // doors
    g.add(box(0.02, 0.18, 0.01, mat('#6a7076', 0.4, 0.8), sx * 0.06, 0, 0.245)); // handles
  }
  return g;
}

const BUILDERS: Record<string, (dims: Dims) => THREE.Group> = {
  'sofa': buildSofa,
  'armchair': buildArmchair,
  'coffee-table': buildCoffeeTable,
  'dining-table': buildDiningTable,
  'dining-chair': buildDiningChair,
  'office-desk': buildOfficeDesk,
  'office-chair': buildOfficeChair,
  'television': buildTelevision,
  'bookshelf': buildBookshelf,
  'bed': buildBed,
  'floor-lamp': buildFloorLamp,
  'indoor-plant': buildIndoorPlant,
  'window': buildWindow,
  'door': buildDoor,
  'cabinet': buildCabinet,
};

/**
 * Build the grouped-primitive model for a catalog asset. Dimensions default
 * to the catalog entry; pass explicit dims only to build a scaled variant.
 * Throws for an unknown asset id — callers must only pass catalog ids.
 */
export function buildAssetGroup(assetId: string, dims?: AssetDimensions): THREE.Group {
  const def = ASSET_BY_ID.get(assetId);
  if (!def) throw new Error(`Unknown asset id: ${assetId}`);
  const builder = BUILDERS[assetId];
  if (!builder) throw new Error(`No geometry builder for asset id: ${assetId}`);
  const group = builder(dims ?? def.dimensions);
  group.name = def.name;
  return group;
}

/** Bounding-box size of a built asset group (used by tests and thumbnails). */
export function assetGroupSize(group: THREE.Group): THREE.Vector3 {
  return new THREE.Box3().setFromObject(group).getSize(new THREE.Vector3());
}

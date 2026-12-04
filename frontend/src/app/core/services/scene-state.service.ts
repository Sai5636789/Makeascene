import { computed, Injectable, signal } from '@angular/core';
import {
  defaultDimensions,
  GeometryType,
  Scene,
  SceneObject,
  Vec3,
} from '../models/scene';
import { AssetDefinition } from '../assets/asset-catalog';

export type TransformMode = 'select' | 'translate' | 'rotate' | 'scale';

/** Bounds of the room floor, when a room exists. */
export interface RoomBounds {
  width: number;
  depth: number;
  centerX: number;
  centerZ: number;
}

const PALETTE = ['#4a90d9', '#d96a5f', '#5cb87a', '#d9a441', '#8e7cc3', '#4db6ac', '#e07a9a'];

/** Names the room endpoint gives its objects; used to re-derive room membership after a reload. */
const ROOM_NAME_PATTERN = /^(floor|wall)/i;

function roomObjectIdsKey(sceneId: string): string {
  return `scenemind:room:${sceneId}`;
}

function uuid(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID();
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
}

/** New client-side object id (UUID) — used by the sync service's duplicate flow. */
export function createObjectId(): string {
  return uuid();
}

/**
 * Single source of truth for scene state in the frontend.
 * The Three.js viewport, hierarchy, and properties panel all read/write
 * through this service; nothing else holds scene state.
 */
@Injectable({ providedIn: 'root' })
export class SceneStateService {
  private readonly sceneSignal = signal<Scene | null>(null);
  private readonly selectedIdSignal = signal<string | null>(null);
  private readonly modeSignal = signal<TransformMode>('select');
  private readonly dirtySignal = signal(false);
  private readonly savingSignal = signal(false);
  private readonly saveErrorSignal = signal<string | null>(null);
  private readonly roomObjectIdsSignal = signal<string[]>([]);
  private readonly hideWallsSignal = signal(false);

  readonly scene = this.sceneSignal.asReadonly();
  readonly selectedId = this.selectedIdSignal.asReadonly();
  readonly transformMode = this.modeSignal.asReadonly();
  readonly dirty = this.dirtySignal.asReadonly();
  readonly saving = this.savingSignal.asReadonly();
  readonly saveError = this.saveErrorSignal.asReadonly();
  readonly roomObjectIds = this.roomObjectIdsSignal.asReadonly();
  readonly hideWalls = this.hideWallsSignal.asReadonly();

  readonly objects = computed(() => this.sceneSignal()?.objects ?? []);
  readonly selectedObject = computed(() => {
    const scene = this.sceneSignal();
    const id = this.selectedIdSignal();
    return scene && id ? (scene.objects.find((o) => o.id === id) ?? null) : null;
  });
  readonly objectCount = computed(() => this.sceneSignal()?.objects.length ?? 0);
  readonly revision = computed(() => this.sceneSignal()?.revision ?? 0);
  readonly roomExists = computed(() => this.roomObjectIdsSignal().length > 0);
  readonly roomWallIds = computed(() => {
    const ids = new Set(this.roomObjectIdsSignal());
    const floor = this.roomFloorObject();
    return this.objects().filter((o) => ids.has(o.id) && o.id !== floor?.id).map((o) => o.id);
  });
  /** The room floor object (the plane among the room objects), if any. */
  readonly roomFloorObject = computed(() => {
    const ids = new Set(this.roomObjectIdsSignal());
    return this.objects().find((o) => ids.has(o.id) && o.type === 'plane') ?? null;
  });
  /** Floor footprint the asset library uses to place new assets inside the room. */
  readonly roomBounds = computed((): RoomBounds | null => {
    const floor = this.roomFloorObject();
    if (!floor || !floor.dimensions.width || !floor.dimensions.height) return null;
    return {
      width: floor.dimensions.width,
      depth: floor.dimensions.height,
      centerX: floor.position[0],
      centerZ: floor.position[2],
    };
  });

  loadScene(scene: Scene): void {
    this.sceneSignal.set(structuredClone(scene));
    this.selectedIdSignal.set(null);
    this.dirtySignal.set(false);
    this.saveErrorSignal.set(null);
    this.deriveRoomObjectIds(scene);
  }

  clear(): void {
    this.sceneSignal.set(null);
    this.selectedIdSignal.set(null);
    this.dirtySignal.set(false);
    this.roomObjectIdsSignal.set([]);
    this.hideWallsSignal.set(false);
  }

  /**
   * Re-derive which objects belong to the room after a (re)load. Priority:
   * ids remembered from the room-create response (also kept in
   * localStorage so a browser refresh restores them), then a name-based
   * fallback for rooms created before this client knew the ids. The
   * fallback requires BOTH a floor-like plane and a wall-like box: the
   * seeded demo scene has a "Floor" plane but no walls, and it is not a
   * room, so a floor alone must not count.
   */
  private deriveRoomObjectIds(scene: Scene): void {
    let stored: string[] = [];
    try {
      stored = JSON.parse(localStorage.getItem(roomObjectIdsKey(scene.sceneId)) ?? '[]') as string[];
    } catch {
      stored = [];
    }
    const known = stored.filter((id) => scene.objects.some((o) => o.id === id));
    if (known.length > 0) {
      this.roomObjectIdsSignal.set(known);
      return;
    }
    const named = scene.objects.filter((o) => ROOM_NAME_PATTERN.test(o.name));
    const hasFloor = named.some((o) => o.type === 'plane' && /^floor/i.test(o.name));
    const hasWall = named.some((o) => o.type !== 'plane' && /^wall/i.test(o.name));
    this.roomObjectIdsSignal.set(hasFloor && hasWall ? named.map((o) => o.id) : []);
  }

  /** Remember the room objects returned by POST .../room (persisted for refresh). */
  setRoomObjectIds(sceneId: string, ids: string[]): void {
    this.roomObjectIdsSignal.set([...ids]);
    try {
      localStorage.setItem(roomObjectIdsKey(sceneId), JSON.stringify(ids));
    } catch {
      // localStorage unavailable — room membership still works this session.
    }
  }

  clearRoomObjectIds(sceneId: string): void {
    this.roomObjectIdsSignal.set([]);
    try {
      localStorage.removeItem(roomObjectIdsKey(sceneId));
    } catch {
      // ignore
    }
  }

  setHideWalls(hidden: boolean): void {
    this.hideWallsSignal.set(hidden);
  }

  setTransformMode(mode: TransformMode): void {
    this.modeSignal.set(mode);
  }

  select(id: string | null): void {
    this.selectedIdSignal.set(id);
  }

  addObject(type: Exclude<GeometryType, 'asset'>): SceneObject {
    const scene = this.sceneSignal();
    if (!scene) throw new Error('No scene loaded.');
    const count = scene.objects.filter((o) => o.type === type).length;
    const n = scene.objects.length;
    // Stagger new objects so they do not stack exactly on the origin.
    const offset = (n % 5) * 0.6 - 1.2;
    const obj: SceneObject = {
      id: uuid(),
      name: `${type.charAt(0).toUpperCase() + type.slice(1)} ${count + 1}`,
      type,
      position: [offset, type === 'plane' ? 0.01 : 0.5, (Math.floor(n / 5) % 3) * 0.8 - 0.8] as Vec3,
      // A plane's raw geometry lies in the XY plane, so it needs the -90° X
      // rotation to lie flat — same convention as the seeded demo floor.
      rotation: type === 'plane' ? [-Math.PI / 2, 0, 0] : [0, 0, 0],
      scale: [1, 1, 1],
      dimensions: defaultDimensions(type),
      material: {
        color: PALETTE[n % PALETTE.length],
        metalness: 0.1,
        roughness: 0.7,
        opacity: 1,
      },
      visible: true,
    };
    this.sceneSignal.update((s) => (s ? { ...s, objects: [...s.objects, obj] } : s));
    this.selectedIdSignal.set(obj.id);
    this.dirtySignal.set(true);
    return obj;
  }

  updateObject(id: string, patch: Partial<SceneObject>): void {
    this.sceneSignal.update((s) => {
      if (!s) return s;
      return {
        ...s,
        objects: s.objects.map((o) => (o.id === id ? { ...o, ...patch } : o)),
      };
    });
    this.dirtySignal.set(true);
  }

  /** Replace position/rotation/scale from a live TransformControls drag. */
  applyTransform(id: string, position: Vec3, rotation: Vec3, scale: Vec3): void {
    this.updateObject(id, { position, rotation, scale });
  }

  deleteObject(id: string): void {
    this.sceneSignal.update((s) => {
      if (!s) return s;
      return { ...s, objects: s.objects.filter((o) => o.id !== id) };
    });
    if (this.selectedIdSignal() === id) this.selectedIdSignal.set(null);
    this.dirtySignal.set(true);
  }

  /** Remove several objects at once (room replacement). */
  removeObjects(ids: string[]): void {
    const idSet = new Set(ids);
    this.sceneSignal.update((s) => {
      if (!s) return s;
      return { ...s, objects: s.objects.filter((o) => !idSet.has(o.id)) };
    });
    if (this.selectedIdSignal() && idSet.has(this.selectedIdSignal() as string)) {
      this.selectedIdSignal.set(null);
    }
    this.dirtySignal.set(true);
  }

  /**
   * Insert or replace one object with the server's authoritative copy
   * (after POST/PATCH .../objects) and select it. Does not touch dirty:
   * the object is persisted, but other local edits may still be unsaved.
   */
  upsertObject(obj: SceneObject): void {
    this.sceneSignal.update((s) => {
      if (!s) return s;
      const exists = s.objects.some((o) => o.id === obj.id);
      return {
        ...s,
        objects: exists ? s.objects.map((o) => (o.id === obj.id ? { ...obj } : o)) : [...s.objects, { ...obj }],
      };
    });
    this.selectedIdSignal.set(obj.id);
  }

  /**
   * Insert or replace one object from a remote (live) event: no selection
   * change and no dirty flag — the change came from elsewhere and is
   * already persisted, so it must not steal the user's selection or mark
   * their own edits unsaved.
   */
  applyRemoteObject(obj: SceneObject): void {
    this.sceneSignal.update((s) => {
      if (!s) return s;
      const exists = s.objects.some((o) => o.id === obj.id);
      return {
        ...s,
        objects: exists ? s.objects.map((o) => (o.id === obj.id ? { ...obj } : o)) : [...s.objects, { ...obj }],
      };
    });
  }

  /** Remove one object from a remote (live) event: no dirty flag. */
  removeRemoteObject(id: string): void {
    this.sceneSignal.update((s) => {
      if (!s) return s;
      return { ...s, objects: s.objects.filter((o) => o.id !== id) };
    });
    if (this.selectedIdSignal() === id) this.selectedIdSignal.set(null);
  }

  /**
   * Adopt the server revision after a successful object mutation
   * (POST/PATCH/DELETE .../objects). The revision is the only thing that
   * changes: the object itself is already in local state, and dirty is
   * left alone because a partial mutation does not persist other local
   * edits — only a full-document Save clears dirty.
   */
  applyServerRevision(revision: number): void {
    this.sceneSignal.update((s) => (s ? { ...s, revision } : s));
  }

  deleteSelected(): void {
    const id = this.selectedIdSignal();
    if (id) this.deleteObject(id);
  }

  toggleVisibility(id: string): void {
    const obj = this.sceneSignal()?.objects.find((o) => o.id === id);
    if (obj) this.updateObject(id, { visible: !obj.visible });
  }

  renameObject(id: string, name: string): void {
    this.updateObject(id, { name: name.trim() || 'Unnamed' });
  }

  /** Called after a successful PUT: adopt the server revision, clear dirty. */
  markSaved(savedScene: Scene): void {
    this.sceneSignal.set(structuredClone(savedScene));
    this.dirtySignal.set(false);
    this.saveErrorSignal.set(null);
  }
  setSaving(saving: boolean): void {
    this.savingSignal.set(saving);
  }

  setSaveError(message: string | null): void {
    this.saveErrorSignal.set(message);
  }

  markDirty(): void {
    this.dirtySignal.set(true);
  }
}

/**
 * Build the SceneObject payload for adding a catalog asset to a scene.
 * Type is "asset" with the catalog assetId; the pivot is the geometric
 * center, so y is half the asset height to stand it on the floor.
 */
export function newAssetObject(asset: AssetDefinition, position: Vec3): SceneObject {
  return {
    id: uuid(),
    name: asset.name,
    type: 'asset',
    assetId: asset.id,
    position,
    rotation: [0, 0, 0],
    scale: [1, 1, 1],
    dimensions: {
      width: asset.dimensions.width,
      height: asset.dimensions.height,
      depth: asset.dimensions.depth,
    },
    material: { color: '#8a8f98', metalness: 0.1, roughness: 0.8, opacity: 1 },
    visible: true,
  };
}

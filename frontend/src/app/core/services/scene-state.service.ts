import { computed, Injectable, signal } from '@angular/core';
import {
  defaultDimensions,
  GeometryType,
  Scene,
  SceneObject,
  Vec3,
} from '../models/scene';

export type TransformMode = 'select' | 'translate' | 'rotate' | 'scale';

const PALETTE = ['#4a90d9', '#d96a5f', '#5cb87a', '#d9a441', '#8e7cc3', '#4db6ac', '#e07a9a'];

function uuid(): string {
  if (typeof crypto !== 'undefined' && 'randomUUID' in crypto) return crypto.randomUUID();
  return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
    const r = (Math.random() * 16) | 0;
    return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
  });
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

  readonly scene = this.sceneSignal.asReadonly();
  readonly selectedId = this.selectedIdSignal.asReadonly();
  readonly transformMode = this.modeSignal.asReadonly();
  readonly dirty = this.dirtySignal.asReadonly();
  readonly saving = this.savingSignal.asReadonly();
  readonly saveError = this.saveErrorSignal.asReadonly();

  readonly objects = computed(() => this.sceneSignal()?.objects ?? []);
  readonly selectedObject = computed(() => {
    const scene = this.sceneSignal();
    const id = this.selectedIdSignal();
    return scene && id ? (scene.objects.find((o) => o.id === id) ?? null) : null;
  });
  readonly objectCount = computed(() => this.sceneSignal()?.objects.length ?? 0);
  readonly revision = computed(() => this.sceneSignal()?.revision ?? 0);

  loadScene(scene: Scene): void {
    this.sceneSignal.set(structuredClone(scene));
    this.selectedIdSignal.set(null);
    this.dirtySignal.set(false);
    this.saveErrorSignal.set(null);
  }

  clear(): void {
    this.sceneSignal.set(null);
    this.selectedIdSignal.set(null);
    this.dirtySignal.set(false);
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

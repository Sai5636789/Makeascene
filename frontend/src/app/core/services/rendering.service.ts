import * as THREE from 'three';
import { OrbitControls } from 'three/addons/controls/OrbitControls.js';
import { TransformControls } from 'three/addons/controls/TransformControls.js';
import { GeometryType, Scene, SceneDimensions, SceneObject, Vec3 } from '../models/scene';
import { buildAssetGroup } from '../assets/asset-builders';
import { exportSceneToGlb } from '../utils/gltf-export';
import { degToRad, radToDeg } from '../utils/transform-math';

export interface RenderingCallbacks {
  onSelect: (id: string | null) => void;
  onTransform: (id: string, position: Vec3, rotation: Vec3, scale: Vec3) => void;
  /** Fired once when a TransformControls drag finishes (mouse up). */
  onTransformEnd: (id: string, position: Vec3, rotation: Vec3, scale: Vec3) => void;
}

export type GizmoMode = 'translate' | 'rotate' | 'scale';

const SELECTED_EMISSIVE = 0x2a5a8a;

/**
 * Owns the single WebGLRenderer for the editor. The renderer is created
 * once per editor mount and never recreated per scene update; scene changes
 * only add/remove/update meshes.
 *
 * Pivot convention (per the scene schema): the pivot is the geometric
 * center of the object; mesh.position is the pivot in world space and
 * rotation/scale apply about it. Procedural geometries are centered at
 * their local origin, so no pivot offset is needed. PlaneGeometry lies in
 * the XY plane by default; the schema rotation (e.g. [-PI/2, 0, 0] for a
 * floor) lays it flat — the geometry itself is never pre-rotated.
 */
export class RenderingService {
  private renderer: THREE.WebGLRenderer | null = null;
  private scene: THREE.Scene | null = null;
  private camera: THREE.PerspectiveCamera | null = null;
  private orbit: OrbitControls | null = null;
  private gizmo: TransformControls | null = null;
  private grid: THREE.GridHelper | null = null;
  private selectionBox: THREE.BoxHelper | null = null;
  private container: HTMLElement | null = null;
  private resizeObserver: ResizeObserver | null = null;
  private rafId = 0;
  private disposed = false;
  private callbacks: RenderingCallbacks | null = null;
  /** One Three.js object per scene object: a Mesh for primitives, a Group for assets. */
  private readonly objects = new Map<string, THREE.Object3D>();
  /** Original emissive per mesh uuid, so group highlights can be restored. */
  private readonly originalEmissive = new Map<string, number>();
  /** Scene-document visibility per object id (before the hide-walls override). */
  private readonly docVisible = new Map<string, boolean>();
  private wallIds = new Set<string>();
  private wallsHidden = false;
  private selectedId: string | null = null;
  private downPos: { x: number; y: number } | null = null;
  private readonly raycaster = new THREE.Raycaster();
  private readonly pointer = new THREE.Vector2();

  private readonly onPointerDown = (e: PointerEvent) => {
    this.downPos = { x: e.clientX, y: e.clientY };
  };

  private readonly onPointerUp = (e: PointerEvent) => {
    if (!this.downPos || !this.renderer || !this.camera || !this.scene) return;
    const moved = Math.hypot(e.clientX - this.downPos.x, e.clientY - this.downPos.y);
    this.downPos = null;
    if (moved > 5) return; // it was a drag, not a click
    const rect = this.renderer.domElement.getBoundingClientRect();
    this.pointer.set(
      ((e.clientX - rect.left) / rect.width) * 2 - 1,
      -((e.clientY - rect.top) / rect.height) * 2 + 1,
    );
    this.raycaster.setFromCamera(this.pointer, this.camera);
    // Recursive: asset objects are Groups, so hits land on child meshes.
    const hits = this.raycaster.intersectObjects([...this.objects.values()], true);
    const hit = hits.find((h) => this.isEffectivelyVisible(h.object));
    if (!hit) {
      this.callbacks?.onSelect(null);
      return;
    }
    // Walk up from the child mesh to the scene object root.
    let node: THREE.Object3D | null = hit.object;
    while (node && !node.userData['sceneObjectId']) node = node.parent;
    this.callbacks?.onSelect(node ? (node.userData['sceneObjectId'] as string) : null);
  };

  /** Visible in the scene document AND not hidden by the hide-walls override. */
  private isEffectivelyVisible(obj: THREE.Object3D): boolean {
    let node: THREE.Object3D | null = obj;
    while (node) {
      if (!node.visible) return false;
      node = node.parent;
    }
    return true;
  }

  private readonly onKeyDown = (e: KeyboardEvent) => {
    if (e.key === 'f' || e.key === 'F') this.focusSelected();
  };

  /** Pure geometry factory — no renderer needed, unit-testable. */
  static createGeometry(type: GeometryType, dims: SceneDimensions): THREE.BufferGeometry {
    switch (type) {
      case 'box':
        return new THREE.BoxGeometry(dims.width ?? 1, dims.height ?? 1, dims.depth ?? 1);
      case 'sphere':
        return new THREE.SphereGeometry(dims.radius ?? 0.5, 48, 32);
      case 'cylinder':
        return new THREE.CylinderGeometry(dims.radiusTop ?? 0.5, dims.radiusBottom ?? 0.5, dims.height ?? 1, 48);
      case 'plane':
        // Raw PlaneGeometry lies in the XY plane facing +Z; the schema
        // rotation lays it flat (the seeded demo floor uses [-PI/2, 0, 0]).
        // Do NOT pre-rotate the geometry — that would double-apply with
        // the mesh rotation stored in the scene document.
        return new THREE.PlaneGeometry(dims.width ?? 2, dims.height ?? 2);
      case 'cone':
        return new THREE.ConeGeometry(dims.radius ?? 0.5, dims.height ?? 1, 48);
      default:
        return new THREE.BoxGeometry(1, 1, 1);
    }
  }

  static meshToTransform(mesh: THREE.Object3D): { position: Vec3; rotation: Vec3; scale: Vec3 } {
    return {
      position: [mesh.position.x, mesh.position.y, mesh.position.z],
      rotation: [mesh.rotation.x, mesh.rotation.y, mesh.rotation.z],
      scale: [mesh.scale.x, mesh.scale.y, mesh.scale.z],
    };
  }

  static applyTransformToMesh(
    mesh: THREE.Object3D,
    position: Vec3,
    rotation: Vec3,
    scale: Vec3,
  ): void {
    mesh.position.set(position[0], position[1], position[2]);
    mesh.rotation.set(rotation[0], rotation[1], rotation[2]);
    mesh.scale.set(scale[0], scale[1], scale[2]);
  }

  /** Degrees (UI) <-> radians (schema) helpers, kept on the service for parity with the panel. */
  static degreesToRadians(deg: Vec3): Vec3 {
    return [degToRad(deg[0]), degToRad(deg[1]), degToRad(deg[2])];
  }

  static radiansToDegrees(rad: Vec3): Vec3 {
    return [radToDeg(rad[0]), radToDeg(rad[1]), radToDeg(rad[2])];
  }

  init(container: HTMLElement, callbacks: RenderingCallbacks): boolean {
    this.container = container;
    this.callbacks = callbacks;
    this.disposed = false;
    try {
      this.renderer = new THREE.WebGLRenderer({ antialias: true });
    } catch {
      return false;
    }
    this.renderer.setPixelRatio(Math.min(window.devicePixelRatio, 2));
    this.renderer.setSize(container.clientWidth, container.clientHeight);
    this.renderer.shadowMap.enabled = true;
    this.renderer.shadowMap.type = THREE.PCFSoftShadowMap;
    this.renderer.domElement.style.display = 'block';
    container.appendChild(this.renderer.domElement);

    this.scene = new THREE.Scene();
    this.scene.background = new THREE.Color('#1a1d21');

    this.camera = new THREE.PerspectiveCamera(
      50,
      container.clientWidth / Math.max(1, container.clientHeight),
      0.1,
      1000,
    );
    this.camera.position.set(6, 5, 8);
    this.camera.lookAt(0, 0.5, 0);

    this.orbit = new OrbitControls(this.camera, this.renderer.domElement);
    this.orbit.enableDamping = true;
    this.orbit.dampingFactor = 0.08;
    this.orbit.target.set(0, 0.5, 0);
    this.orbit.maxPolarAngle = Math.PI / 2 - 0.02;

    this.gizmo = new TransformControls(this.camera, this.renderer.domElement);
    this.gizmo.setSize(0.85);
    this.scene.add(this.gizmo.getHelper());
    this.gizmo.addEventListener('dragging-changed', (e) => {
      const dragging = (e as unknown as { value: boolean }).value;
      if (this.orbit) this.orbit.enabled = !dragging;
      // Drag finished: persist once (the viewport forwards this to the
      // sync service). Live movement is reported via objectChange only.
      if (!dragging && this.gizmo?.object && this.selectedId) {
        const t = RenderingService.meshToTransform(this.gizmo.object);
        this.callbacks?.onTransformEnd(this.selectedId, t.position, t.rotation, t.scale);
      }
    });
    this.gizmo.addEventListener('objectChange', () => {
      const obj = this.gizmo?.object;
      if (!obj || !this.selectedId) return;
      const t = RenderingService.meshToTransform(obj);
      this.callbacks?.onTransform(this.selectedId, t.position, t.rotation, t.scale);
      this.updateSelectionBox();
    });

    this.grid = new THREE.GridHelper(20, 20, 0x3a414c, 0x2a2f37);
    this.scene.add(this.grid);

    const ambient = new THREE.AmbientLight(0xffffff, 0.6);
    this.scene.add(ambient);
    const directional = new THREE.DirectionalLight(0xffffff, 1.2);
    directional.position.set(5, 8, 5);
    directional.castShadow = true;
    directional.shadow.mapSize.set(2048, 2048);
    directional.shadow.camera.left = -12;
    directional.shadow.camera.right = 12;
    directional.shadow.camera.top = 12;
    directional.shadow.camera.bottom = -12;
    this.scene.add(directional);

    this.renderer.domElement.addEventListener('pointerdown', this.onPointerDown);
    this.renderer.domElement.addEventListener('pointerup', this.onPointerUp);
    window.addEventListener('keydown', this.onKeyDown);

    this.resizeObserver = new ResizeObserver(() => this.resize());
    this.resizeObserver.observe(container);

    const loop = () => {
      if (this.disposed) return;
      this.rafId = requestAnimationFrame(loop);
      this.orbit?.update();
      if (this.renderer && this.scene && this.camera) {
        this.renderer.render(this.scene, this.camera);
      }
    };
    loop();
    return true;
  }

  get webglAvailable(): boolean {
    return this.renderer !== null;
  }

  loadScene(scene: Scene): void {
    if (!this.scene) return;
    for (const id of [...this.objects.keys()]) this.removeObject(id);
    this.select(null);
    this.docVisible.clear();
    this.scene.background = new THREE.Color(scene.environment.backgroundColor);
    if (this.grid) this.grid.visible = scene.environment.gridVisible;
    for (const obj of scene.objects) this.addObject(obj);
  }

  addObject(obj: SceneObject): void {
    if (!this.scene) return;
    let root: THREE.Object3D;
    if (obj.type === 'asset' && obj.assetId) {
      // Grouped-primitive model from the asset builders, sized to the
      // object's catalog dimensions and centered on the pivot.
      root = buildAssetGroup(obj.assetId, {
        width: obj.dimensions.width ?? 1,
        height: obj.dimensions.height ?? 1,
        depth: obj.dimensions.depth ?? 1,
      });
    } else {
      const material = new THREE.MeshStandardMaterial({
        color: new THREE.Color(obj.material.color),
        metalness: obj.material.metalness ?? 0.1,
        roughness: obj.material.roughness ?? 0.7,
        opacity: obj.material.opacity ?? 1,
        transparent: (obj.material.opacity ?? 1) < 1,
      });
      const mesh = new THREE.Mesh(RenderingService.createGeometry(obj.type, obj.dimensions), material);
      mesh.castShadow = obj.type !== 'plane';
      mesh.receiveShadow = true;
      root = mesh;
    }
    root.userData['sceneObjectId'] = obj.id;
    this.docVisible.set(obj.id, obj.visible);
    root.visible = this.effectiveVisible(obj.id, obj.visible);
    RenderingService.applyTransformToMesh(root, obj.position, obj.rotation, obj.scale);
    this.scene.add(root);
    this.objects.set(obj.id, root);
  }

  updateObject(obj: SceneObject): void {
    const root = this.objects.get(obj.id);
    if (!root) {
      this.addObject(obj);
      return;
    }
    // Asset groups carry their own per-part colors from the builder; the
    // stored material color is metadata only and does not recolor them.
    if (root instanceof THREE.Mesh) {
      const mat = root.material as THREE.MeshStandardMaterial;
      mat.color.set(obj.material.color);
      mat.metalness = obj.material.metalness ?? 0.1;
      mat.roughness = obj.material.roughness ?? 0.7;
      mat.opacity = obj.material.opacity ?? 1;
      mat.transparent = (obj.material.opacity ?? 1) < 1;
      mat.needsUpdate = true;
    }
    this.docVisible.set(obj.id, obj.visible);
    root.visible = this.effectiveVisible(obj.id, obj.visible);
    RenderingService.applyTransformToMesh(root, obj.position, obj.rotation, obj.scale);
    if (this.selectedId === obj.id) this.updateSelectionBox();
  }

  removeObject(id: string): void {
    const root = this.objects.get(id);
    if (!root) return;
    if (this.selectedId === id) this.select(null);
    this.scene?.remove(root);
    root.traverse((child) => {
      const mesh = child as THREE.Mesh;
      if (mesh.isMesh) {
        mesh.geometry.dispose();
        (mesh.material as THREE.Material).dispose();
        // Drop the saved highlight colour with the mesh: otherwise the
        // uuid-keyed map keeps one entry per removed object forever (and
        // could restore a stale colour if a uuid were ever reused).
        this.originalEmissive.delete(mesh.uuid);
      }
    });
    this.objects.delete(id);
    this.docVisible.delete(id);
  }

  /** Wall objects for the hide-walls view override (floor excluded by the caller). */
  setWallObjects(ids: string[]): void {
    this.wallIds = new Set(ids);
    this.applyWallVisibility();
  }

  /** Hide wall objects without deleting them; reappear when toggled off. */
  setWallsHidden(hidden: boolean): void {
    this.wallsHidden = hidden;
    this.applyWallVisibility();
  }

  private effectiveVisible(id: string, docVisible: boolean): boolean {
    return docVisible && !(this.wallsHidden && this.wallIds.has(id));
  }

  private applyWallVisibility(): void {
    for (const [id, root] of this.objects) {
      root.visible = this.effectiveVisible(id, this.docVisible.get(id) ?? true);
    }
  }

  select(id: string | null): void {
    if (this.selectedId && this.selectedId !== id) this.clearHighlight(this.selectedId);
    this.selectedId = id;
    if (id) {
      const root = this.objects.get(id);
      if (root) {
        this.setHighlight(root, true);
        if (this.gizmo) {
          const mode = this.gizmo.getMode();
          this.gizmo.attach(root);
          this.gizmo.setMode(mode);
        }
        this.updateSelectionBox();
        return;
      }
    }
    this.gizmo?.detach();
    this.clearSelectionBox();
  }

  setGizmoMode(mode: GizmoMode | null): void {
    if (!this.gizmo) return;
    if (mode === null) {
      this.gizmo.detach();
      this.clearSelectionBox();
      return;
    }
    this.gizmo.setMode(mode);
    if (this.selectedId) {
      const root = this.objects.get(this.selectedId);
      if (root) this.gizmo.attach(root);
    }
  }

  resetCamera(): void {
    if (!this.camera || !this.orbit) return;
    this.camera.position.set(6, 5, 8);
    this.orbit.target.set(0, 0.5, 0);
    this.orbit.update();
  }

  /**
   * Capture the viewport as a PNG data URL. The renderer is created
   * without preserveDrawingBuffer, so the buffer is only valid in the
   * same task as a render — render synchronously here, then read the
   * canvas before the browser composites (and clears) it. Returns null
   * when WebGL is not running.
   */
  capturePng(): string | null {
    if (!this.renderer || !this.scene || !this.camera) return null;
    this.renderer.render(this.scene, this.camera);
    return this.renderer.domElement.toDataURL('image/png');
  }

  /**
   * Export the scene's objects as a binary GLB. A throwaway scene holds
   * clones of the object roots only — the grid, lights and gizmo helper
   * of the live scene are not scene content and are left out. The
   * clones share geometry/material with the live objects, so nothing is
   * disposed here (disposing would break the live scene).
   */
  async exportGlb(): Promise<Blob> {
    if (!this.scene) throw new Error('No scene is loaded — cannot export a 3D model.');
    const exportRoot = new THREE.Scene();
    for (const root of this.objects.values()) exportRoot.add(root.clone());
    return exportSceneToGlb(exportRoot);
  }

  focusSelected(): void {
    const root = this.selectedId ? this.objects.get(this.selectedId) : null;
    if (!root || !this.camera || !this.orbit) return;
    const box = new THREE.Box3().setFromObject(root);
    const center = box.getCenter(new THREE.Vector3());
    const size = box.getSize(new THREE.Vector3()).length();
    const dir = this.camera.position.clone().sub(this.orbit.target).normalize();
    this.orbit.target.copy(center);
    this.camera.position.copy(center).add(dir.multiplyScalar(Math.max(3, size * 2.2)));
    this.orbit.update();
  }

  /** Emissive highlight on every mesh of an object (a Group for assets). */
  private setHighlight(root: THREE.Object3D, on: boolean): void {
    root.traverse((child) => {
      const mesh = child as THREE.Mesh;
      if (!mesh.isMesh) return;
      const mat = mesh.material as THREE.MeshStandardMaterial;
      if (!mat || !('emissive' in mat)) return;
      if (on) {
        if (!this.originalEmissive.has(mesh.uuid)) this.originalEmissive.set(mesh.uuid, mat.emissive.getHex());
        mat.emissive.setHex(SELECTED_EMISSIVE);
        mat.emissiveIntensity = 0.55;
      } else {
        mat.emissive.setHex(this.originalEmissive.get(mesh.uuid) ?? 0x000000);
        mat.emissiveIntensity = 1;
      }
    });
  }

  private clearHighlight(id: string): void {
    const root = this.objects.get(id);
    if (!root) return;
    this.setHighlight(root, false);
  }

  private updateSelectionBox(): void {
    if (!this.scene) return;
    const root = this.selectedId ? this.objects.get(this.selectedId) : null;
    this.clearSelectionBox();
    if (root) {
      this.selectionBox = new THREE.BoxHelper(root, 0x4a90d9);
      this.scene.add(this.selectionBox);
    }
  }

  private clearSelectionBox(): void {
    if (this.selectionBox && this.scene) {
      this.scene.remove(this.selectionBox);
      this.selectionBox.dispose();
      this.selectionBox = null;
    }
  }

  private resize(): void {
    if (!this.container || !this.renderer || !this.camera) return;
    const w = this.container.clientWidth;
    const h = Math.max(1, this.container.clientHeight);
    this.camera.aspect = w / h;
    this.camera.updateProjectionMatrix();
    this.renderer.setSize(w, h);
  }

  dispose(): void {
    this.disposed = true;
    cancelAnimationFrame(this.rafId);
    this.resizeObserver?.disconnect();
    this.resizeObserver = null;
    window.removeEventListener('keydown', this.onKeyDown);
    if (this.renderer) {
      this.renderer.domElement.removeEventListener('pointerdown', this.onPointerDown);
      this.renderer.domElement.removeEventListener('pointerup', this.onPointerUp);
    }
    for (const id of [...this.objects.keys()]) this.removeObject(id);
    this.clearSelectionBox();
    this.gizmo?.dispose();
    this.orbit?.dispose();
    this.renderer?.dispose();
    if (this.renderer && this.container?.contains(this.renderer.domElement)) {
      this.container.removeChild(this.renderer.domElement);
    }
    this.renderer = null;
    this.scene = null;
    this.camera = null;
    this.orbit = null;
    this.gizmo = null;
    this.container = null;
    this.callbacks = null;
  }
}

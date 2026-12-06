import { Component, effect, ElementRef, inject, OnDestroy, signal, ViewChild } from '@angular/core';
import { RenderingService } from '../../core/services/rendering.service';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { Scene } from '../../core/models/scene';

/**
 * Hosts the Three.js canvas. Owns one RenderingService instance for the
 * lifetime of the editor; the renderer is never recreated per scene update.
 */
@Component({
  selector: 'app-viewport',
  template: `
    <div #host class="viewport-host">
      @if (!webglOk()) {
        <div class="webgl-error" role="alert">
          WebGL is unavailable in this browser — the 3D viewport cannot render.
        </div>
      }
    </div>
  `,
  styles: [`
    .viewport-host { position: relative; width: 100%; height: 100%; overflow: hidden; background: #1a1d21; }
    .viewport-host canvas { display: block; }
    .webgl-error { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; color: var(--sm-danger); padding: 24px; text-align: center; }
  `],
})
export class ViewportComponent implements OnDestroy {
  @ViewChild('host', { static: true }) host!: ElementRef<HTMLElement>;

  private readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);
  private readonly rendering = new RenderingService();

  readonly webglOk = signal(true);
  private lastSyncedSceneId: string | null = null;
  /** Serialized form of each object at its last sync — unchanged objects are skipped. */
  private readonly lastSynced = new Map<string, string>();

  constructor() {
    // Selection sync: hierarchy/properties -> viewport.
    effect(() => {
      const id = this.state.selectedId();
      if (this.rendering.webglAvailable) this.rendering.select(id);
    });
    // Transform-mode sync: toolbar -> gizmo.
    effect(() => {
      const mode = this.state.transformMode();
      if (!this.rendering.webglAvailable) return;
      if (mode === 'select') this.rendering.setGizmoMode(null);
      else this.rendering.setGizmoMode(mode);
    });
    // Active-run lock: detach the gizmo so no drag can start while the
    // agent is working (camera focus/orbit still work — they mutate nothing).
    effect(() => {
      const locked = this.realtime.agentRunActive();
      if (locked && this.rendering.webglAvailable) this.rendering.setGizmoMode(null);
    });
    // Hide-walls sync: room panel toggle -> renderer wall override.
    effect(() => {
      const ids = this.state.roomWallIds();
      if (this.rendering.webglAvailable) this.rendering.setWallObjects(ids);
    });
    effect(() => {
      const hidden = this.state.hideWalls();
      if (this.rendering.webglAvailable) this.rendering.setWallsHidden(hidden);
    });
  }

  ngAfterViewInit(): void {
    const ok = this.rendering.init(this.host.nativeElement, {
      onSelect: (id) => this.state.select(id),
      onTransform: (id, position, rotation, scale) => this.state.applyTransform(id, position, rotation, scale),
      // Persist once, when the drag finishes — never on every mousemove.
      // A drag that ends after an agent run started is not persisted:
      // the local transform stays unsaved (dirty) rather than fighting
      // the agent's changes on the server.
      onTransformEnd: (id, position, rotation, scale) => {
        if (this.realtime.agentRunActive()) {
          this.sync.showToast('Agent run in progress — the move was not saved.', 'error');
          return;
        }
        void this.sync.persistTransform(id, position, rotation, scale);
      },
    });
    this.webglOk.set(ok);
  }

  /** Load a full scene, or diff-sync objects into the existing meshes. */
  syncScene(scene: Scene): void {
    if (!this.rendering.webglAvailable) return;
    if (this.lastSyncedSceneId !== scene.sceneId) {
      this.rendering.loadScene(scene);
      this.lastSyncedSceneId = scene.sceneId;
      this.lastSynced.clear();
      for (const obj of scene.objects) this.lastSynced.set(obj.id, JSON.stringify(obj));
      return;
    }
    // Incremental: only objects whose document actually changed are
    // re-applied to the renderer — a live event for one object never
    // rebuilds or re-touches the rest of the scene.
    for (const obj of scene.objects) {
      const signature = JSON.stringify(obj);
      if (this.lastSynced.get(obj.id) === signature) continue;
      this.lastSynced.set(obj.id, signature);
      this.rendering.updateObject(obj);
    }
    // Removals are handled by the editor calling removeObject directly.
  }

  removeObject(id: string): void {
    this.lastSynced.delete(id);
    this.rendering.removeObject(id);
  }

  resetCamera(): void {
    this.rendering.resetCamera();
  }

  focusSelected(): void {
    this.rendering.focusSelected();
  }

  /** PNG screenshot of the current viewport, or null when WebGL is not running. */
  captureScreenshot(): string | null {
    return this.rendering.capturePng();
  }

  /** Binary GLB export of the scene's objects. */
  exportGlb(): Promise<Blob> {
    return this.rendering.exportGlb();
  }

  ngOnDestroy(): void {
    this.rendering.dispose();
  }
}

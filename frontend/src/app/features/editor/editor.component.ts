import { Component, effect, ElementRef, inject, OnDestroy, OnInit, signal, ViewChild } from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { HttpErrorResponse } from '@angular/common/http';
import { ApiService } from '../../core/services/api.service';
import { SceneStateService, TransformMode } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { SceneExportService, sceneDownloadName } from '../../core/services/scene-export.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { Scene } from '../../core/models/scene';
import { ViewportComponent } from './viewport.component';
import { HierarchyComponent } from './hierarchy.component';
import { AssetLibraryComponent } from './asset-library.component';
import { RoomBuilderComponent } from './room-builder.component';
import { PropertiesPanelComponent } from './properties-panel.component';
import { ValidationPanelComponent } from './validation-panel.component';
import { AiAgentPanelComponent } from './ai-agent-panel.component';

type RightTab = 'agent' | 'properties' | 'validation';

@Component({
  selector: 'app-editor',
  imports: [
    RouterLink,
    ViewportComponent,
    HierarchyComponent,
    AssetLibraryComponent,
    RoomBuilderComponent,
    PropertiesPanelComponent,
    ValidationPanelComponent,
    AiAgentPanelComponent,
  ],
  template: `
    <div class="editor">
      <header class="toolbar">
        <a routerLink="/" class="back" title="Back to projects">← Projects</a>
        <span class="divider"></span>
        <span class="project-name" title="Project">{{ projectName() }}</span>
        <span class="scene-name">{{ state.scene()?.name ?? 'Loading…' }}</span>
        <span class="divider"></span>
        <button type="button" class="tool-btn primary" (click)="save()" [disabled]="!state.scene() || state.saving()">
          {{ state.saving() ? 'Saving…' : 'Save' }}{{ state.dirty() ? ' ●' : '' }}
        </button>
        <button type="button" class="tool-btn" (click)="undo()" [disabled]="!sync.canUndo() || realtime.agentRunActive()" [title]="undoTitle()" aria-label="Undo">↶ Undo</button>
        <button type="button" class="tool-btn" (click)="redo()" [disabled]="!sync.canRedo() || realtime.agentRunActive()" [title]="redoTitle()" aria-label="Redo">↷ Redo</button>
        <span class="divider"></span>
        <div class="mode-group" role="group" aria-label="Transform mode">
          @for (mode of modes; track mode.value) {
            <button type="button" class="tool-btn" [class.active]="state.transformMode() === mode.value"
              [attr.aria-pressed]="state.transformMode() === mode.value"
              (click)="state.setTransformMode(mode.value)" [disabled]="realtime.agentRunActive()" [title]="mode.title">{{ mode.label }}</button>
          }
        </div>
        <div class="export-wrap">
          <button type="button" class="tool-btn" (click)="toggleExportMenu()" [disabled]="!state.scene()" [attr.aria-expanded]="exportMenuOpen()" aria-haspopup="menu" title="Export or import this scene">Export ▾</button>
          @if (exportMenuOpen()) {
            <div class="menu-overlay" (click)="closeExportMenu()"></div>
            <div class="export-menu" role="menu">
              <button type="button" class="export-item" role="menuitem" (click)="exportJson()">Scene JSON (.json)<small>Download the current scene document</small></button>
              <button type="button" class="export-item" role="menuitem" (click)="triggerImport()">Import scene (.json)…<small>Replace this scene from a file (validated by the server)</small></button>
              <button type="button" class="export-item" role="menuitem" (click)="exportPng()">Screenshot (.png)<small>Download the viewport as an image</small></button>
              <button type="button" class="export-item" role="menuitem" (click)="exportGlb()" [disabled]="exportingGlb()">{{ exportingGlb() ? 'Exporting 3D model…' : '3D model (.glb)' }}<small>Download the scene as a glTF binary model</small></button>
            </div>
          }
        </div>
        <input #importInput type="file" accept=".json,application/json" hidden (change)="onImportFileSelected($event)">
        <span class="spacer"></span>
        <button type="button" class="tool-btn" (click)="viewport?.resetCamera()" title="Reset camera">Reset camera</button>
        <button type="button" class="tool-btn" (click)="viewport?.focusSelected()" [disabled]="!state.selectedId()" title="Focus on selected (F)">Focus (F)</button>
      </header>

      @if (loadError()) {
        <div class="load-error" role="alert">
          {{ loadError() }}
          <button type="button" class="tool-btn" (click)="reload()">Retry</button>
        </div>
      }
      @if (state.saveError()) {
        <div class="load-error" role="alert">
          {{ state.saveError() }}
          <button type="button" class="tool-btn" (click)="reload()">Reload scene from server</button>
        </div>
      }
      @if (realtime.agentRunActive()) {
        <div class="lock-notice" role="status">
          Agent run in progress — manual editing is paused until it finishes. Camera controls still work.
        </div>
      }
      @if (sync.toast(); as toast) {
        <div class="toast" [class.error]="toast.kind === 'error'" role="status">
          {{ toast.message }}
          <button type="button" (click)="sync.dismissToast()" aria-label="Dismiss">✕</button>
        </div>
      }

      <div class="editor-body">
        <aside class="left-panel" [style.width.px]="leftWidth()">
          <app-hierarchy></app-hierarchy>
          <app-asset-library></app-asset-library>
          <app-room-builder></app-room-builder>
        </aside>
        <div class="drag-divider" (pointerdown)="startResize($event, 'left')" role="separator" aria-label="Resize left panel"></div>

        <main class="viewport-area">
          <app-viewport #viewport></app-viewport>
          @if (!state.scene() && !loadError()) {
            <div class="viewport-loading">Loading scene…</div>
          }
        </main>

        <div class="drag-divider" (pointerdown)="startResize($event, 'right')" role="separator" aria-label="Resize right panel"></div>
        <aside class="right-panel" [style.width.px]="rightWidth()">
          <div class="tabs" role="tablist">
            @for (tab of tabs; track tab.value) {
              <button type="button" role="tab" class="tab" [class.active]="rightTab() === tab.value"
                [attr.aria-selected]="rightTab() === tab.value" (click)="rightTab.set(tab.value)">{{ tab.label }}</button>
            }
          </div>
          <div class="tab-body">
            @if (rightTab() === 'agent') { <app-ai-agent-panel></app-ai-agent-panel> }
            @else if (rightTab() === 'properties') { <app-properties-panel></app-properties-panel> }
            @else { <app-validation-panel></app-validation-panel> }
          </div>
        </aside>
      </div>

      <footer class="status-bar">
        <span class="status-item">
          <span class="status-dot" [class.ok]="api.backendStatus() === 'connected'" [class.bad]="api.backendStatus() === 'unreachable'"></span>
          Backend: {{ api.backendStatus() }}
        </span>
        <span class="status-item">
          <span class="status-dot" [class.ok]="realtime.isConnected()" [class.bad]="realtime.connectionState() === 'offline'"></span>
          Live: {{ realtime.connectionState() }}
        </span>
        <span class="status-item">Revision: {{ state.revision() }}</span>
        <span class="status-item">Objects: {{ state.objectCount() }}</span>
        <span class="status-item">Rendering: {{ viewport?.webglOk() === false ? 'WebGL unavailable' : 'renderer OK' }}</span>
        <span class="status-item muted">
          @if (state.saving()) { Saving… }
          @else if (state.dirty()) { Unsaved changes }
          @else if (state.scene()) { All changes saved }
        </span>
        <span class="status-item muted right">Click to select · Drag to orbit · F focuses selection · Del deletes</span>
      </footer>
    </div>
  `,
  styles: [`
    .editor { display: flex; flex-direction: column; height: 100vh; background: var(--sm-bg); }
    .toolbar { display: flex; align-items: center; gap: 6px; height: 44px; padding: 0 10px; background: var(--sm-surface); border-bottom: 1px solid var(--sm-border); flex-shrink: 0; }
    .back { color: var(--sm-text-muted); font-size: 12px; white-space: nowrap; }
    .back:hover { color: var(--sm-text); }
    .divider { width: 1px; height: 20px; background: var(--sm-border); margin: 0 4px; flex-shrink: 0; }
    .project-name { font-weight: 600; font-size: 13px; white-space: nowrap; }
    .scene-name { color: var(--sm-text-muted); font-size: 12px; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
    .tool-btn { padding: 5px 10px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; white-space: nowrap; }
    .tool-btn:hover:not(:disabled) { border-color: var(--sm-border-strong); background: var(--sm-surface-2); }
    .tool-btn:disabled { opacity: 0.45; cursor: not-allowed; }
    .tool-btn.primary { background: var(--sm-accent); border-color: var(--sm-accent); color: #fff; }
    .tool-btn.primary:hover:not(:disabled) { background: var(--sm-accent-hover); }
    .tool-btn.active { background: rgba(74, 144, 217, 0.25); border-color: var(--sm-accent); color: #bcd8f5; }
    .mode-group { display: flex; gap: 4px; }
    .export-wrap { position: relative; }
    .export-menu { position: absolute; top: 100%; right: 0; min-width: 230px; background: var(--sm-surface); border: 1px solid var(--sm-border); border-radius: 6px; padding: 4px; z-index: 50; }
    .export-item { display: block; width: 100%; text-align: left; padding: 7px 10px; background: none; border: none; border-radius: 4px; color: var(--sm-text); font-size: 12px; cursor: pointer; }
    .export-item:hover:not(:disabled) { background: var(--sm-surface-2); }
    .export-item:disabled { opacity: 0.45; cursor: not-allowed; }
    .export-item small { display: block; color: var(--sm-text-muted); font-size: 11px; }
    .menu-overlay { position: fixed; inset: 0; z-index: 40; }
    .spacer { flex: 1; }
    .load-error,.lock-notice,.toast { display: flex; align-items: center; gap: 12px; padding: 8px 12px; font-size: 12px; }
    .load-error { background: rgba(217, 106, 95, 0.12); border-bottom: 1px solid rgba(217, 106, 95, 0.4); color: #f0a49c; }
    .toast { background: rgba(74, 144, 217, 0.12); border-bottom: 1px solid rgba(74, 144, 217, 0.4); color: #bcd8f5; }
    .toast.error { background: rgba(217, 106, 95, 0.12); border-bottom-color: rgba(217, 106, 95, 0.4); color: #f0a49c; }
    .toast button { margin-left: auto; padding: 2px 8px; background: none; border: none; color: inherit; cursor: pointer; }
    .lock-notice { background: rgba(217, 164, 65, 0.12); border-bottom: 1px solid rgba(217, 164, 65, 0.4); color: #e8c87a; }
    .editor-body { display: flex; flex: 1; min-height: 0; }
    .left-panel,.right-panel { background: var(--sm-surface); display: flex; flex-direction: column; flex-shrink: 0; }
    .left-panel { width: 248px; min-width: 180px; max-width: 420px; border-right: 1px solid var(--sm-border); overflow-y: auto; }
    .right-panel { width: 300px; min-width: 220px; max-width: 480px; border-left: 1px solid var(--sm-border); }
    .drag-divider { width: 4px; flex-shrink: 0; cursor: col-resize; background: transparent; }
    .drag-divider:hover { background: var(--sm-accent); }
    .viewport-area { flex: 1; min-width: 0; position: relative; }
    .viewport-area app-viewport { display: block; height: 100%; }
    .viewport-loading { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; color: var(--sm-text-muted); pointer-events: none; }
    .tabs { display: flex; border-bottom: 1px solid var(--sm-border); flex-shrink: 0; }
    .tab { flex: 1; padding: 9px 4px; background: none; border: none; border-bottom: 2px solid transparent; color: var(--sm-text-muted); font-size: 12px; cursor: pointer; }
    .tab.active { color: var(--sm-text); border-bottom-color: var(--sm-accent); }
    .tab-body { flex: 1; overflow-y: auto; min-height: 0; }
    .status-bar { display: flex; align-items: center; gap: 18px; height: 28px; padding: 0 12px; background: var(--sm-surface); border-top: 1px solid var(--sm-border); font-size: 11px; color: var(--sm-text-muted); flex-shrink: 0; font-family: var(--sm-mono); }
    .status-item { display: flex; align-items: center; gap: 6px; white-space: nowrap; }
    .status-item.right { margin-left: auto; }
    .status-dot { width: 7px; height: 7px; border-radius: 50%; background: var(--sm-warn); }
    .status-dot.ok { background: var(--sm-ok); }
    .status-dot.bad { background: var(--sm-danger); }
  `],
})
export class EditorComponent implements OnInit, OnDestroy {
  @ViewChild('viewport') viewport?: ViewportComponent;
  @ViewChild('importInput') importInput?: ElementRef<HTMLInputElement>;

  readonly api = inject(ApiService);
  readonly state = inject(SceneStateService);
  readonly sync = inject(SceneSyncService);
  readonly exportService = inject(SceneExportService);
  readonly realtime = inject(RealtimeService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);

  readonly projectName = signal('…');
  readonly loadError = signal<string | null>(null);
  readonly rightTab = signal<RightTab>('properties');
  readonly leftWidth = signal(248);
  readonly rightWidth = signal(300);
  readonly exportMenuOpen = signal(false);
  readonly exportingGlb = signal(false);

  readonly modes: { value: TransformMode; label: string; title: string }[] = [
    { value: 'select', label: 'Select', title: 'Select objects (click)' },
    { value: 'translate', label: 'Move', title: 'Move selected object' },
    { value: 'rotate', label: 'Rotate', title: 'Rotate selected object' },
    { value: 'scale', label: 'Scale', title: 'Scale selected object' },
  ];
  readonly tabs: { value: RightTab; label: string }[] = [
    { value: 'agent', label: 'AI Agent' },
    { value: 'properties', label: 'Object Properties' },
    { value: 'validation', label: 'Validation' },
  ];

  private projectId = '';
  private sceneId = '';
  private prevObjectIds = new Set<string>();
  private readonly onKeyDown = (e: KeyboardEvent) => {
    const target = e.target as HTMLElement | null;
    if (target && (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.tagName === 'SELECT')) return;
    if (e.key === 'Escape' && this.exportMenuOpen()) {
      this.exportMenuOpen.set(false);
      return;
    }
    if ((e.ctrlKey || e.metaKey) && !e.altKey && (e.key === 'z' || e.key === 'Z')) {
      e.preventDefault();
      if (e.shiftKey) this.redo();
      else this.undo();
      return;
    }
    if ((e.ctrlKey || e.metaKey) && !e.altKey && (e.key === 'y' || e.key === 'Y')) {
      e.preventDefault();
      this.redo();
      return;
    }
    if ((e.key === 'Delete' || e.key === 'Backspace') && this.state.selectedId()) {
      e.preventDefault();
      this.deleteSelected();
    }
  };

  constructor() {
    // Keep the viewport in sync with scene state (add/update/remove).
    effect(() => {
      const scene = this.state.scene();
      const vp = this.viewport;
      if (!scene || !vp) return;
      const currentIds = new Set(scene.objects.map((o) => o.id));
      for (const id of this.prevObjectIds) {
        if (!currentIds.has(id)) vp.removeObject(id);
      }
      this.prevObjectIds = currentIds;
      vp.syncScene(scene);
    });
  }

  ngOnInit(): void {
    window.addEventListener('keydown', this.onKeyDown);
    this.projectId = this.route.snapshot.paramMap.get('projectId') ?? '';
    this.sceneId = this.route.snapshot.paramMap.get('sceneId') ?? '';
    this.sync.setContext(this.projectId, this.sceneId);
    this.realtime.connect(this.projectId, this.sceneId);
    this.api.checkBackend().subscribe();
    this.api.listProjects().subscribe({
      next: (projects) => {
        this.projectName.set(projects.find((p) => p.id === this.projectId)?.name ?? 'Project');
      },
      error: () => this.projectName.set('Project'),
    });
    this.loadScene();
  }

  ngOnDestroy(): void {
    window.removeEventListener('keydown', this.onKeyDown);
    this.realtime.disconnect();
    this.sync.clearHistory();
    this.state.clear();
  }

  reload(): void {
    this.loadError.set(null);
    this.state.setSaveError(null);
    this.loadScene();
  }

  loadScene(): void {
    this.api.getScene(this.projectId, this.sceneId).subscribe({
      next: (scene: Scene) => {
        this.state.loadScene(scene);
        this.prevObjectIds = new Set(scene.objects.map((o) => o.id));
        this.viewport?.syncScene(scene);
        // Seed the undo/redo stacks from the server's version list.
        void this.sync.initHistory();
        // Live events that arrived before the scene loaded are reconciled
        // here (a newer revision triggers one authoritative reload).
        this.realtime.afterSceneLoaded();
      },
      error: (err: HttpErrorResponse) => {
        this.loadError.set(
          err.status === 0
            ? 'Cannot reach the backend at localhost:8080 — the scene could not be loaded. Start the backend and retry.'
            : err.status === 404
              ? 'Scene not found on the backend.'
              : 'Failed to load the scene.',
        );
      },
    });
  }

  save(): void {
    const scene = this.state.scene();
    if (!scene || this.state.saving()) return;
    this.state.setSaving(true);
    this.state.setSaveError(null);
    // Through the sync queue so the PUT cannot race an in-flight
    // incremental mutation (see SceneSyncService).
    this.sync.saveScene().then(
      (saved) => {
        this.state.setSaving(false);
        this.state.markSaved(saved);
      },
      (err: unknown) => {
        this.state.setSaving(false);
        if (err instanceof HttpErrorResponse && err.status === 409) {
          this.state.setSaveError(
            'Save conflict (409): the scene changed on the server since you loaded it (stale revision). Reloading the latest version — your unsaved edits will be lost.',
          );
          this.loadScene();
        } else if (err instanceof HttpErrorResponse && err.status === 0) {
          this.state.setSaveError('Save failed — cannot reach the backend at localhost:8080.');
        } else {
          this.state.setSaveError('Save failed — the server returned an error.');
        }
      },
    );
  }

  deleteSelected(): void {
    const id = this.state.selectedId();
    if (!id) return;
    if (this.realtime.agentRunActive()) {
      this.sync.showToast('Agent run in progress — editing is paused until it finishes.', 'error');
      return;
    }
    // Server delete (DELETE .../objects with expectedRevision), not a
    // local-only removal — the object must disappear for everyone.
    void this.sync.deleteObject(id);
  }

  // --- Undo / redo (restore-based; see SceneSyncService) ---

  undo(): void {
    if (this.realtime.agentRunActive()) {
      this.sync.showToast('Agent run in progress — undo is paused until it finishes.', 'error');
      return;
    }
    void this.sync.undo();
  }

  redo(): void {
    if (this.realtime.agentRunActive()) {
      this.sync.showToast('Agent run in progress — redo is paused until it finishes.', 'error');
      return;
    }
    void this.sync.redo();
  }

  undoTitle(): string {
    if (this.realtime.agentRunActive()) return 'Undo is unavailable while an agent run is active';
    if (this.sync.historyBusy()) return 'Undo in progress…';
    if (!this.sync.canUndo()) return this.sync.historyReady() ? 'Nothing to undo' : 'Loading history…';
    return 'Undo the last change (Ctrl+Z)';
  }

  redoTitle(): string {
    if (this.realtime.agentRunActive()) return 'Redo is unavailable while an agent run is active';
    if (this.sync.historyBusy()) return 'Redo in progress…';
    if (!this.sync.canRedo()) return this.sync.historyReady() ? 'Nothing to redo' : 'Loading history…';
    return 'Redo the undone change (Ctrl+Shift+Z)';
  }

  // --- Export / import ---

  toggleExportMenu(): void {
    this.exportMenuOpen.update((open) => !open);
  }

  closeExportMenu(): void {
    this.exportMenuOpen.set(false);
  }

  exportJson(): void {
    const scene = this.state.scene();
    this.closeExportMenu();
    if (!scene) return;
    this.exportService.exportSceneJson(scene);
    this.sync.showToast(`Downloaded ${sceneDownloadName(scene, 'json')}.`);
  }

  triggerImport(): void {
    this.closeExportMenu();
    this.importInput?.nativeElement.click();
  }

  async onImportFileSelected(event: Event): Promise<void> {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    try {
      const imported = await this.exportService.importSceneFile(file);
      this.sync.showToast(`Imported ${file.name} — revision ${imported.revision}.`);
    } catch (err) {
      this.sync.showToast(err instanceof Error ? err.message : 'Could not import the file.', 'error');
    }
  }

  exportPng(): void {
    this.closeExportMenu();
    const scene = this.state.scene();
    if (!scene) return;
    const dataUrl = this.viewport?.captureScreenshot() ?? null;
    if (!dataUrl) {
      this.sync.showToast('Screenshot is unavailable — the 3D viewport is not rendering.', 'error');
      return;
    }
    this.exportService.downloadDataUrl(dataUrl, sceneDownloadName(scene, 'png'));
    this.sync.showToast(`Downloaded ${sceneDownloadName(scene, 'png')}.`);
  }

  async exportGlb(): Promise<void> {
    this.closeExportMenu();
    const scene = this.state.scene();
    if (!scene || this.exportingGlb()) return;
    this.exportingGlb.set(true);
    try {
      const blob = await (this.viewport?.exportGlb() ?? Promise.reject(new Error('The 3D viewport is not ready.')));
      this.exportService.downloadBlob(blob, sceneDownloadName(scene, 'glb'));
      this.sync.showToast(`Downloaded ${sceneDownloadName(scene, 'glb')}.`);
    } catch (err) {
      this.sync.showToast(
        err instanceof Error ? `3D model export failed — ${err.message}` : '3D model export failed.',
        'error',
      );
    } finally {
      this.exportingGlb.set(false);
    }
  }

  startResize(event: PointerEvent, side: 'left' | 'right'): void {
    event.preventDefault();
    const startX = event.clientX;
    const startWidth = side === 'left' ? this.leftWidth() : this.rightWidth();
    const onMove = (e: PointerEvent) => {
      const dx = e.clientX - startX;
      const next = side === 'left' ? startWidth + dx : startWidth - dx;
      const clamped = Math.min(480, Math.max(180, next));
      if (side === 'left') this.leftWidth.set(clamped);
      else this.rightWidth.set(clamped);
    };
    const onUp = () => {
      window.removeEventListener('pointermove', onMove);
      window.removeEventListener('pointerup', onUp);
    };
    window.addEventListener('pointermove', onMove);
    window.addEventListener('pointerup', onUp);
  }
}

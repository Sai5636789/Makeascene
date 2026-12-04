import { Component, computed, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';

@Component({
  selector: 'app-hierarchy',
  imports: [FormsModule],
  template: `
    <div class="panel-section">
      <div class="section-title">Hierarchy</div>
      <input
        class="search"
        type="search"
        placeholder="Filter objects…"
        aria-label="Filter objects"
        [ngModel]="filter()"
        (ngModelChange)="filter.set($event)"
      />
      <ul class="object-list">
        @for (obj of filteredObjects(); track obj.id) {
          <li
            class="object-row"
            [class.selected]="state.selectedId() === obj.id"
            (click)="state.select(obj.id)"
            (keydown.enter)="state.select(obj.id)"
            tabindex="0"
            role="option"
            [attr.aria-selected]="state.selectedId() === obj.id"
          >
            <span class="obj-type">{{ obj.type }}</span>
            <span class="obj-name" [title]="obj.name">{{ obj.name }}</span>
            <button
              class="icon-btn"
              type="button"
              [disabled]="locked()"
              [attr.aria-label]="(obj.visible ? 'Hide ' : 'Show ') + obj.name"
              [attr.title]="obj.visible ? 'Hide object' : 'Show object'"
              (click)="toggleVisibility($event, obj.id)"
            >{{ obj.visible ? '◉' : '○' }}</button>
            <button
              class="icon-btn danger"
              type="button"
              [disabled]="locked()"
              [attr.aria-label]="'Delete ' + obj.name"
              title="Delete object"
              (click)="deleteObject($event, obj.id)"
            >✕</button>
          </li>
        } @empty {
          <li class="empty">
            @if (state.objectCount() === 0) { No objects yet — add one from the asset library below. }
            @else { No objects match the filter. }
          </li>
        }
      </ul>
    </div>
  `,
  styles: [`
    .panel-section { display: flex; flex-direction: column; min-height: 0; }
    .section-title { font-size: 11px; font-weight: 600; letter-spacing: 0.08em; text-transform: uppercase; color: var(--sm-text-muted); padding: 10px 12px 6px; }
    .search { margin: 0 12px 8px; padding: 6px 8px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; outline: none; }
    .search:focus { border-color: var(--sm-accent); }
    .object-list { list-style: none; margin: 0; padding: 0 6px 8px; overflow-y: auto; }
    .object-row { display: flex; align-items: center; gap: 8px; padding: 5px 8px; border-radius: 4px; cursor: pointer; font-size: 12px; }
    .object-row:hover { background: var(--sm-surface-3); }
    .object-row.selected { background: rgba(74, 144, 217, 0.18); box-shadow: inset 2px 0 0 var(--sm-accent); }
    .obj-type { color: var(--sm-text-faint); font-family: var(--sm-mono); font-size: 10px; width: 52px; flex-shrink: 0; }
    .obj-name { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
    .icon-btn { background: none; border: none; color: var(--sm-text-muted); cursor: pointer; padding: 2px 4px; font-size: 12px; line-height: 1; }
    .icon-btn:hover { color: var(--sm-text); }
    .icon-btn.danger:hover { color: var(--sm-danger); }
    .empty { color: var(--sm-text-faint); font-size: 12px; padding: 8px; }
  `],
})
export class HierarchyComponent {
  readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);
  readonly filter = signal('');

  /** True while an agent run is active — hide/delete are disabled. */
  locked(): boolean {
    return this.realtime.agentRunActive();
  }

  readonly filteredObjects = computed(() => {
    const q = this.filter().trim().toLowerCase();
    const objects = this.state.objects();
    if (!q) return objects;
    return objects.filter((o) => o.name.toLowerCase().includes(q) || o.type.includes(q));
  });

  toggleVisibility(event: Event, id: string): void {
    event.stopPropagation();
    if (this.locked()) return;
    this.state.toggleVisibility(id);
    const updated = this.state.objects().find((o) => o.id === id);
    if (updated) void this.sync.persistObjectPatch(id, { visible: updated.visible });
  }

  deleteObject(event: Event, id: string): void {
    event.stopPropagation();
    if (this.locked()) return;
    void this.sync.deleteObject(id);
  }
}

import { Component, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';

/**
 * Room construction panel: width, depth, height, wall thickness, floor
 * and wall materials, with a "Create room" action that calls
 * POST .../room and renders the floor + walls.
 *
 * If a room already exists, creating another asks for confirmation first
 * and replaces it (old room objects are deleted, then the new room is
 * created). The "Hide walls" toggle hides wall objects from view without
 * deleting them, so the interior is visible from above.
 */
@Component({
  selector: 'app-room-builder',
  imports: [FormsModule],
  template: `
    <div class="panel-section">
      <div class="section-title">Room</div>

      @if (state.roomExists()) {
        <p class="room-info">
          Room: {{ boundsText() }}
          <label class="hide-walls">
            <input type="checkbox" [checked]="state.hideWalls()" (change)="toggleHideWalls($event)" />
            Hide walls
          </label>
        </p>
      } @else {
        <p class="hint">No room yet — create one to build inside it.</p>
      }

      <div class="form">
        <label>Width (m)
          <input type="number" step="0.1" min="1" [(ngModel)]="width" [disabled]="busy()" />
        </label>
        <label>Depth (m)
          <input type="number" step="0.1" min="1" [(ngModel)]="depth" [disabled]="busy()" />
        </label>
        <label>Height (m)
          <input type="number" step="0.1" min="2" [(ngModel)]="height" [disabled]="busy()" />
        </label>
        <label>Wall thickness (m)
          <input type="number" step="0.01" min="0.05" [(ngModel)]="wallThickness" [disabled]="busy()" />
        </label>
        <label>Floor material (hex colour, e.g. #9c7b54)
          <input type="text" [(ngModel)]="floorMaterial" placeholder="#rrggbb" title="A hex colour such as #9c7b54 — colour names are not accepted" [disabled]="busy()" />
        </label>
        <label>Wall material (hex colour, e.g. #ddd6c9)
          <input type="text" [(ngModel)]="wallMaterial" placeholder="#rrggbb" title="A hex colour such as #ddd6c9 — colour names are not accepted" [disabled]="busy()" />
        </label>
      </div>

      @if (error()) {
        <p class="error" role="alert">{{ error() }}</p>
      }

      @if (confirmReplace()) {
        <div class="confirm" role="alert">
          <p>A room already exists. Replace it? The old floor and walls will be deleted.</p>
          <div class="confirm-actions">
            <button type="button" class="btn danger" (click)="create(true)" [disabled]="busy() || locked()">
              {{ busy() ? 'Replacing…' : 'Replace room' }}
            </button>
            <button type="button" class="btn" (click)="confirmReplace.set(false)" [disabled]="busy()">Cancel</button>
          </div>
        </div>
      } @else {
        <button type="button" class="btn primary" (click)="create(false)" [disabled]="busy() || !state.scene() || locked()">
          {{ busy() ? 'Creating…' : state.roomExists() ? 'Create new room' : 'Create room' }}
        </button>
      }
      @if (locked()) {
        <p class="hint">Room changes are paused while an agent run is active.</p>
      }
    </div>
  `,
  styles: [`
    .panel-section { border-top: 1px solid var(--sm-border); padding-bottom: 12px; }
    .section-title { font-size: 11px; font-weight: 600; letter-spacing: 0.08em; text-transform: uppercase; color: var(--sm-text-muted); padding: 10px 12px 6px; }
    .hint { color: var(--sm-text-faint); font-size: 11px; margin: 0 12px 8px; }
    .room-info { color: var(--sm-text-muted); font-size: 12px; margin: 0 12px 8px; display: flex; align-items: center; justify-content: space-between; gap: 8px; }
    .hide-walls { display: flex; align-items: center; gap: 4px; cursor: pointer; color: var(--sm-text); font-size: 12px; }
    .hide-walls input { accent-color: var(--sm-accent); }
    .form { display: grid; grid-template-columns: 1fr 1fr; gap: 6px; padding: 0 12px 8px; }
    .form label { display: flex; flex-direction: column; gap: 3px; font-size: 11px; color: var(--sm-text-faint); }
    .form input { width: 100%; padding: 5px 6px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; box-sizing: border-box; }
    .form input:focus { border-color: var(--sm-accent); outline: none; }
    .error { color: var(--sm-danger); font-size: 12px; margin: 0 12px 8px; }
    .confirm { margin: 0 12px 8px; padding: 8px; background: rgba(217, 164, 65, 0.1); border: 1px solid rgba(217, 164, 65, 0.5); border-radius: 5px; font-size: 12px; }
    .confirm p { margin: 0 0 8px; line-height: 1.4; }
    .confirm-actions { display: flex; gap: 6px; }
    .btn { padding: 6px 10px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; margin: 0 12px; }
    .btn:hover:not(:disabled) { border-color: var(--sm-border-strong); }
    .btn:disabled { opacity: 0.45; cursor: not-allowed; }
    .btn.primary { background: var(--sm-accent); border-color: var(--sm-accent); color: #fff; }
    .btn.primary:hover:not(:disabled) { background: var(--sm-accent-hover); }
    .btn.danger { border-color: rgba(217, 106, 95, 0.6); color: var(--sm-danger); margin: 0; }
    .confirm-actions .btn { margin: 0; }
  `],
})
export class RoomBuilderComponent {
  readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);

  readonly width = signal(6);
  readonly depth = signal(5);
  readonly height = signal(2.7);
  readonly wallThickness = signal(0.15);
  readonly floorMaterial = signal('#9c7b54');
  readonly wallMaterial = signal('#ddd6c9');
  readonly busy = signal(false);
  readonly error = signal<string | null>(null);
  readonly confirmReplace = signal(false);

  boundsText(): string {
    const b = this.state.roomBounds();
    if (!b) return 'unknown size';
    return `${b.width} × ${b.depth} m`;
  }

  /** True while an agent run is active — room create/replace is disabled. */
  locked(): boolean {
    return this.realtime.agentRunActive();
  }

  toggleHideWalls(event: Event): void {
    const checked = (event.target as HTMLInputElement).checked;
    this.state.setHideWalls(checked);
  }

  async create(confirmed: boolean): Promise<void> {
    if (this.busy() || !this.state.scene() || this.locked()) return;
    if (this.state.roomExists() && !confirmed) {
      this.confirmReplace.set(true);
      return;
    }
    this.confirmReplace.set(false);
    this.error.set(null);
    const req = {
      width: Number(this.width()),
      depth: Number(this.depth()),
      height: Number(this.height()),
      wallThickness: Number(this.wallThickness()),
      floorMaterial: this.floorMaterial().trim() || '#9c7b54',
      wallMaterial: this.wallMaterial().trim() || '#ddd6c9',
    };
    if (![req.width, req.depth, req.height, req.wallThickness].every((v) => Number.isFinite(v) && v > 0)) {
      this.error.set('Width, depth, height, and wall thickness must be positive numbers.');
      return;
    }
    if (!/^#[0-9a-fA-F]{6}$/.test(req.floorMaterial) || !/^#[0-9a-fA-F]{6}$/.test(req.wallMaterial)) {
      this.error.set('Floor and wall materials must be hex colours such as #9c7b54 — colour names are not accepted.');
      return;
    }
    this.busy.set(true);
    try {
      const ok = this.state.roomExists()
        ? await this.sync.replaceRoom(req)
        : await this.sync.createRoom(req);
      if (!ok) this.error.set('The room could not be created — see the message above.');
    } finally {
      this.busy.set(false);
    }
  }
}

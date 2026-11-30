import { Component, inject } from '@angular/core';
import { GEOMETRY_LABELS, GeometryType } from '../../core/models/scene';
import { SceneStateService } from '../../core/services/scene-state.service';

const PROCEDURAL: Exclude<GeometryType, 'asset'>[] = ['box', 'sphere', 'cylinder', 'plane', 'cone'];

@Component({
  selector: 'app-asset-library',
  template: `
    <div class="panel-section">
      <div class="section-title">Asset library</div>
      <p class="hint">Procedural primitives — click to add to the scene.</p>
      <div class="asset-grid">
        @for (type of types; track type) {
          <button type="button" class="asset-btn" (click)="add(type)" [attr.aria-label]="'Add ' + labels[type]">
            <span class="asset-glyph" aria-hidden="true">{{ glyphs[type] }}</span>
            {{ labels[type] }}
          </button>
        }
      </div>
    </div>
  `,
  styles: [`
    .panel-section { border-top: 1px solid var(--sm-border); padding-bottom: 12px; }
    .section-title { font-size: 11px; font-weight: 600; letter-spacing: 0.08em; text-transform: uppercase; color: var(--sm-text-muted); padding: 10px 12px 6px; }
    .hint { color: var(--sm-text-faint); font-size: 11px; margin: 0 12px 8px; }
    .asset-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 6px; padding: 0 12px; }
    .asset-btn { display: flex; align-items: center; gap: 8px; padding: 7px 9px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; text-align: left; }
    .asset-btn:hover { border-color: var(--sm-accent); }
    .asset-glyph { font-size: 14px; color: var(--sm-accent); width: 16px; text-align: center; }
  `],
})
export class AssetLibraryComponent {
  private readonly state = inject(SceneStateService);

  readonly types = PROCEDURAL;
  readonly labels = GEOMETRY_LABELS;
  readonly glyphs: Record<Exclude<GeometryType, 'asset'>, string> = {
    box: '▣',
    sphere: '●',
    cylinder: '▭',
    plane: '▤',
    cone: '▲',
  };

  add(type: Exclude<GeometryType, 'asset'>): void {
    this.state.addObject(type);
  }
}

import { Component, computed, inject, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import {
  ASSET_CATEGORIES,
  ASSET_CATALOG,
  AssetCategory,
  AssetDefinition,
  filterAssets,
  formatDimensions,
} from '../../core/assets/asset-catalog';
import { ApiService } from '../../core/services/api.service';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { ThumbnailService } from '../../core/services/thumbnail.service';

/**
 * The procedural asset library: the 15 catalog assets with real rendered
 * thumbnails, a search box (name/description/tags), and category filter
 * chips. Clicking an asset adds it to the scene via POST .../objects.
 *
 * The list comes from GET /api/v1/assets when the backend serves it and
 * falls back to the identical local catalog otherwise, so the library
 * works before the endpoint lands. Thumbnails are rendered offscreen
 * from the real geometry — never placeholder grey boxes.
 */
/** True only for a loadable thumbnail URL — http(s) or an inline data URL. */
export function isRealThumbnailUrl(value: string | null | undefined): value is string {
  return !!value && (value.startsWith('http://') || value.startsWith('https://') || value.startsWith('data:'));
}

@Component({
  selector: 'app-asset-library',
  imports: [FormsModule],
  template: `
    <div class="panel-section">
      <div class="section-title">Asset library</div>
      <input
        class="search"
        type="search"
        placeholder="Search assets…"
        aria-label="Search assets"
        [ngModel]="query()"
        (ngModelChange)="query.set($event)"
      />
      <div class="chips" role="group" aria-label="Filter by category">
        @for (cat of categories; track cat) {
          <button type="button" class="chip" [class.active]="category() === cat"
            [attr.aria-pressed]="category() === cat" (click)="category.set(cat)">{{ cat }}</button>
        }
      </div>

      @if (loading()) {
        <p class="status">Loading assets…</p>
      } @else if (loadError()) {
        <p class="status error" role="alert">{{ loadError() }}</p>
      }

      <div class="asset-grid">
        @for (asset of filteredAssets(); track asset.id) {
          <button type="button" class="asset-card" (click)="add(asset)"
            [disabled]="addingId() === asset.id || !state.scene() || locked()"
            [attr.aria-label]="'Add ' + asset.name + ' to the scene'">
            @if (thumbnailFor(asset); as thumb) {
              <img class="thumb" [src]="thumb" [alt]="asset.name + ' preview'" />
            } @else {
              <span class="thumb-missing" aria-hidden="true">{{ asset.name.charAt(0) }}</span>
            }
            <span class="asset-name">{{ asset.name }}</span>
            <span class="asset-dims">{{ formatDimensions(asset.dimensions) }}</span>
            <span class="asset-cat">{{ asset.category }}</span>
            @if (addingId() === asset.id) {
              <span class="adding">Adding…</span>
            }
          </button>
        } @empty {
          @if (!loading()) {
            <p class="status">No assets match the search.</p>
          }
        }
      </div>
      <p class="hint">{{ filteredAssets().length }} of {{ assets().length }} assets · click to add to the scene
        @if (locked()) { — paused while an agent run is active }
      </p>
    </div>
  `,
  styles: [`
    .panel-section { border-top: 1px solid var(--sm-border); padding-bottom: 12px; }
    .section-title { font-size: 11px; font-weight: 600; letter-spacing: 0.08em; text-transform: uppercase; color: var(--sm-text-muted); padding: 10px 12px 6px; }
    .search { margin: 0 12px 8px; padding: 6px 8px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; outline: none; width: calc(100% - 24px); box-sizing: border-box; }
    .search:focus { border-color: var(--sm-accent); }
    .chips { display: flex; flex-wrap: wrap; gap: 4px; padding: 0 12px 8px; }
    .chip { padding: 3px 8px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 12px; color: var(--sm-text-muted); cursor: pointer; font-size: 11px; }
    .chip:hover { border-color: var(--sm-border-strong); color: var(--sm-text); }
    .chip.active { background: rgba(74, 144, 217, 0.25); border-color: var(--sm-accent); color: #bcd8f5; }
    .status { color: var(--sm-text-faint); font-size: 12px; margin: 0 12px 8px; }
    .status.error { color: var(--sm-danger); }
    .asset-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 6px; padding: 0 12px; }
    .asset-card { display: flex; flex-direction: column; align-items: stretch; gap: 2px; padding: 6px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; text-align: left; position: relative; }
    .asset-card:hover:not(:disabled) { border-color: var(--sm-accent); }
    .asset-card:disabled { opacity: 0.6; cursor: wait; }
    .thumb { width: 100%; aspect-ratio: 4 / 3; object-fit: cover; border-radius: 3px; display: block; background: #2e3238; }
    .thumb-missing { width: 100%; aspect-ratio: 4 / 3; display: flex; align-items: center; justify-content: center; border-radius: 3px; background: #2e3238; color: var(--sm-text-faint); font-size: 28px; font-weight: 600; }
    .asset-name { font-weight: 600; font-size: 12px; }
    .asset-dims { color: var(--sm-text-muted); font-size: 11px; font-family: var(--sm-mono); }
    .asset-cat { color: var(--sm-text-faint); font-size: 10px; text-transform: uppercase; letter-spacing: 0.05em; }
    .adding { position: absolute; inset: 0; display: flex; align-items: center; justify-content: center; background: rgba(20, 22, 26, 0.7); color: var(--sm-text); font-size: 12px; border-radius: 5px; }
    .hint { color: var(--sm-text-faint); font-size: 11px; margin: 8px 12px 0; }
  `],
})
export class AssetLibraryComponent implements OnInit {
  private readonly api = inject(ApiService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);
  private readonly thumbnails = inject(ThumbnailService);
  readonly state = inject(SceneStateService);

  readonly assets = signal<AssetDefinition[]>(ASSET_CATALOG);
  readonly loading = signal(false);
  readonly loadError = signal<string | null>(null);
  readonly query = signal('');
  readonly category = signal<AssetCategory | 'All'>('All');
  readonly addingId = signal<string | null>(null);
  /** Rendered thumbnail data URLs, keyed by asset id; updated as they render. */
  readonly thumbUrls = signal<Record<string, string>>({});

  readonly categories: ('All' | AssetCategory)[] = ['All', ...ASSET_CATEGORIES];

  readonly filteredAssets = computed(() =>
    filterAssets(this.assets(), this.query(), this.category()),
  );

  ngOnInit(): void {
    this.loading.set(true);
    this.api.listAssets().subscribe({
      next: (dtos) => {
        this.loading.set(false);
        if (dtos.length > 0) {
          // Server list wins; keep the local catalog's shape.
          this.assets.set(
            dtos.map((d) => ({
              id: d.id,
              name: d.name,
              category: (ASSET_CATEGORIES.includes(d.category as AssetCategory)
                ? d.category
                : 'Decor') as AssetCategory,
              description: d.description,
              tags: d.tags ?? [],
              dimensions: d.dimensions,
              thumbnail: d.thumbnail,
              pivot: 'center',
              license: 'CC0',
            })),
          );
        }
        this.renderThumbnails();
      },
      error: () => {
        // Backend list unavailable (endpoint not live yet, or offline):
        // the identical local catalog keeps the library working.
        this.loading.set(false);
        this.loadError.set('Asset list from the server is unavailable — showing the built-in catalog.');
        this.renderThumbnails();
      },
    });
  }

  formatDimensions(asset: AssetDefinition['dimensions']): string {
    return formatDimensions(asset);
  }

  /** True while an agent run is active — adding assets is disabled. */
  locked(): boolean {
    return this.realtime.agentRunActive();
  }

  /** Locally rendered thumbnail first; the server value only when it is a real URL. */
  thumbnailFor(asset: AssetDefinition): string | null {
    const local = this.thumbUrls()[asset.id];
    if (local) return local;
    if (isRealThumbnailUrl(asset.thumbnail)) return asset.thumbnail;
    return null;
  }

  async add(asset: AssetDefinition): Promise<void> {
    if (this.addingId() || !this.state.scene() || this.locked()) return;
    this.addingId.set(asset.id);
    try {
      await this.sync.addAsset(asset);
    } finally {
      this.addingId.set(null);
    }
  }

  private renderThumbnails(): void {
    const urls: Record<string, string> = {};
    let changed = false;
    for (const asset of this.assets()) {
      // Only skip rendering when the server gave a real, loadable URL.
      // A "procedural:<id>" token is not a URL and must be rendered locally.
      if (isRealThumbnailUrl(asset.thumbnail)) continue;
      const url = this.thumbnails.generate(asset.id);
      if (url) {
        urls[asset.id] = url;
        changed = true;
      }
    }
    if (changed) this.thumbUrls.set(urls);
  }
}

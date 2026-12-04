import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { SceneObject, Vec3 } from '../../core/models/scene';
import { radToDeg, degToRad, round3 } from '../../core/utils/transform-math';

type Axis = 0 | 1 | 2;

/**
 * Object properties for the selected object. Rotation is displayed in
 * degrees and stored as radians; position/scale are in meters.
 *
 * Edits update local state immediately (so the viewport follows) and
 * persist to the server via PATCH with the current expectedRevision —
 * rename, visibility, material, dimensions, and numeric transforms all
 * reach the backend at once instead of waiting for a full-document
 * Save. A stale 409 reloads the authoritative scene (the sync service's
 * established pattern). While an agent run is active on the scene,
 * every editing control is disabled.
 */
@Component({
  selector: 'app-properties-panel',
  imports: [FormsModule],
  template: `
    @if (state.selectedObject(); as obj) {
      <div class="props">
        @if (locked()) {
          <p class="lock-note" role="status">Agent run in progress — editing is paused until it finishes.</p>
        }
        <label class="field">
          <span>Name</span>
          <input type="text" [value]="obj.name" [disabled]="locked()" (change)="rename(obj, $any($event.target).value)" />
        </label>
        <div class="field"><span>Type</span><strong>{{ obj.type }}</strong></div>
        <div class="field"><span>ID</span><code class="id">{{ obj.id }}</code></div>

        <div class="group-title">Position (m)</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="0.1" [value]="obj.position[axis]" [disabled]="locked()"
                (change)="setVec(obj, 'position', axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Rotation (°)</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="5" [value]="deg(obj.rotation[axis])" [disabled]="locked()"
                (change)="setRotation(obj, axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Scale</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="0.1" min="0" [value]="obj.scale[axis]" [disabled]="locked()"
                (change)="setVec(obj, 'scale', axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Dimensions (m)</div>
        <div class="dims">
          @for (key of dimensionKeys(obj); track key) {
            <label> {{ key }}
              <input type="number" step="0.1" min="0.01" [value]="obj.dimensions[key]" [disabled]="locked()"
                (change)="setDimension(obj, key, $any($event.target).value)" />
            </label>
          }
          @if (dimensionKeys(obj).length === 0) {
            <span class="muted">No editable dimensions for this type.</span>
          }
        </div>

        <div class="group-title">Material</div>
        @if (obj.type === 'asset') {
          <p class="muted">Asset colors are fixed by the model — recoloring applies to procedural primitives only.</p>
        } @else {
          <label class="field">
            <span>Color</span>
            <span class="color-row">
              <input type="color" [value]="obj.material.color" [disabled]="locked()"
                (input)="setColor(obj, $any($event.target).value)"
                (change)="persistColor(obj, $any($event.target).value)" />
              <code>{{ obj.material.color }}</code>
            </span>
          </label>
        }
        <label class="field">
          <span>Metalness {{ fmt(obj.material.metalness ?? 0.1) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.metalness ?? 0.1" [disabled]="locked()"
            (input)="setMaterial(obj, 'metalness', $any($event.target).value)"
            (change)="persistMaterial(obj, 'metalness', $any($event.target).value)" />
        </label>
        <label class="field">
          <span>Roughness {{ fmt(obj.material.roughness ?? 0.7) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.roughness ?? 0.7" [disabled]="locked()"
            (input)="setMaterial(obj, 'roughness', $any($event.target).value)"
            (change)="persistMaterial(obj, 'roughness', $any($event.target).value)" />
        </label>
        <label class="field">
          <span>Opacity {{ fmt(obj.material.opacity ?? 1) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.opacity ?? 1" [disabled]="locked()"
            (input)="setMaterial(obj, 'opacity', $any($event.target).value)"
            (change)="persistMaterial(obj, 'opacity', $any($event.target).value)" />
        </label>

        <label class="field check">
          <input type="checkbox" [checked]="obj.visible" [disabled]="locked()" (change)="toggleVisibility(obj)" />
          <span>Visible</span>
        </label>

        <button type="button" class="duplicate-btn" [disabled]="locked()" (click)="duplicate(obj)">Duplicate object</button>
        <button type="button" class="delete-btn" [disabled]="locked()" (click)="deleteObject(obj)">Delete object</button>
      </div>
    } @else {
      <p class="empty">No object selected. Click an object in the viewport or the hierarchy.</p>
    }
  `,
  styles: [`
    .props { padding: 12px; display: flex; flex-direction: column; gap: 10px; }
    .field { display: flex; flex-direction: column; gap: 4px; font-size: 12px; color: var(--sm-text-muted); }
    .field > input[type='text'] { padding: 6px 8px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; }
    .field > input[type='text']:focus { border-color: var(--sm-accent); outline: none; }
    .field strong { color: var(--sm-text); font-weight: 600; }
    .id { font-family: var(--sm-mono); font-size: 10px; color: var(--sm-text-faint); word-break: break-all; }
    .group-title { font-size: 11px; font-weight: 600; letter-spacing: 0.06em; text-transform: uppercase; color: var(--sm-text-muted); border-top: 1px solid var(--sm-border); padding-top: 10px; }
    .vec3, .dims { display: grid; grid-template-columns: 1fr 1fr 1fr; gap: 6px; }
    .vec3 label, .dims label { display: flex; flex-direction: column; gap: 3px; font-size: 11px; color: var(--sm-text-faint); }
    .vec3 input, .dims input { width: 100%; padding: 5px 6px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; }
    .vec3 input:focus, .dims input:focus { border-color: var(--sm-accent); outline: none; }
    .color-row { display: flex; align-items: center; gap: 8px; }
    .color-row input[type='color'] { width: 36px; height: 26px; padding: 0; border: 1px solid var(--sm-border); border-radius: 4px; background: none; cursor: pointer; }
    .color-row code { font-family: var(--sm-mono); font-size: 11px; color: var(--sm-text-muted); }
    input[type='range'] { width: 100%; accent-color: var(--sm-accent); }
    .check { flex-direction: row; align-items: center; gap: 8px; color: var(--sm-text); cursor: pointer; }
    .check input { accent-color: var(--sm-accent); }
    .delete-btn { margin-top: 4px; padding: 7px; background: none; border: 1px solid rgba(217, 106, 95, 0.5); color: var(--sm-danger); border-radius: 5px; cursor: pointer; }
    .delete-btn:hover { background: rgba(217, 106, 95, 0.12); }
    .delete-btn:disabled, .duplicate-btn:disabled { opacity: 0.45; cursor: not-allowed; }
    .duplicate-btn { padding: 7px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; }
    .duplicate-btn:hover:not(:disabled) { border-color: var(--sm-border-strong); }
    .lock-note { color: var(--sm-warn); font-size: 12px; margin: 0; line-height: 1.4; }
    input:disabled { opacity: 0.55; }
    .empty { color: var(--sm-text-faint); font-size: 12px; padding: 16px 12px; margin: 0; }
    .muted { color: var(--sm-text-faint); font-size: 12px; }
  `],
})
export class PropertiesPanelComponent {
  readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);
  readonly axes: Axis[] = [0, 1, 2];
  readonly axisLabels: Record<Axis, string> = { 0: 'X', 1: 'Y', 2: 'Z' };

  /** True while an agent run is active — every editing control is disabled. */
  locked(): boolean {
    return this.realtime.agentRunActive();
  }

  deg(radians: number): number {
    return round3(radToDeg(radians));
  }

  fmt(v: number): string {
    return v.toFixed(2);
  }

  dimensionKeys(obj: SceneObject): (keyof SceneObject['dimensions'])[] {
    return Object.keys(obj.dimensions) as (keyof SceneObject['dimensions'])[];
  }

  rename(obj: SceneObject, name: string): void {
    if (this.locked()) return;
    const clean = name.trim() || 'Unnamed';
    // A change event can fire twice for one edit (a programmatic
    // change plus the native blur change); skip a no-op so no redundant
    // PATCH races the next mutation.
    if (clean === obj.name) return;
    this.state.renameObject(obj.id, clean);
    void this.sync.persistObjectPatch(obj.id, { name: clean });
  }

  setVec(obj: SceneObject, field: 'position' | 'scale', axis: Axis, raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value) || this.locked()) return;
    if (round3(value) === obj[field][axis]) return;
    const vec: Vec3 = [...obj[field]];
    vec[axis] = round3(value);
    this.state.updateObject(obj.id, { [field]: vec });
    const updated = this.state.selectedObject() ?? obj;
    void this.sync.persistTransform(
      obj.id,
      field === 'position' ? vec : updated.position,
      updated.rotation,
      field === 'scale' ? vec : updated.scale,
    );
  }

  setRotation(obj: SceneObject, axis: Axis, raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value) || this.locked()) return;
    if (round3(degToRad(value)) === obj.rotation[axis]) return;
    const vec: Vec3 = [...obj.rotation];
    vec[axis] = round3(degToRad(value));
    this.state.updateObject(obj.id, { rotation: vec });
    const updated = this.state.selectedObject() ?? obj;
    void this.sync.persistTransform(obj.id, updated.position, vec, updated.scale);
  }

  setDimension(obj: SceneObject, key: keyof SceneObject['dimensions'], raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value) || value <= 0 || this.locked()) return;
    if (round3(value) === obj.dimensions[key]) return;
    this.state.updateObject(obj.id, { dimensions: { ...obj.dimensions, [key]: round3(value) } });
    void this.sync.persistObjectPatch(obj.id, {
      dimensions: { ...obj.dimensions, [key]: round3(value) },
    });
  }

  /** Live local preview while dragging the color picker; persisted on change. */
  setColor(obj: SceneObject, color: string): void {
    this.state.updateObject(obj.id, { material: { ...obj.material, color } });
  }

  persistColor(obj: SceneObject, color: string): void {
    if (this.locked()) return;
    void this.sync.persistObjectPatch(obj.id, { material: { ...obj.material, color } });
  }

  /** Live local preview while dragging a slider; persisted on change. */
  setMaterial(obj: SceneObject, key: 'metalness' | 'roughness' | 'opacity', raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value)) return;
    this.state.updateObject(obj.id, { material: { ...obj.material, [key]: value } });
  }

  persistMaterial(obj: SceneObject, key: 'metalness' | 'roughness' | 'opacity', raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value) || this.locked()) return;
    void this.sync.persistObjectPatch(obj.id, { material: { ...obj.material, [key]: value } });
  }

  toggleVisibility(obj: SceneObject): void {
    if (this.locked()) return;
    this.state.toggleVisibility(obj.id);
    const updated = this.state.selectedObject() ?? obj;
    void this.sync.persistObjectPatch(obj.id, { visible: updated.visible });
  }

  duplicate(obj: SceneObject): void {
    if (this.locked()) return;
    void this.sync.duplicateObject(obj.id);
  }

  deleteObject(obj: SceneObject): void {
    if (this.locked()) return;
    void this.sync.deleteObject(obj.id);
  }
}

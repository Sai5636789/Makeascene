import { Component, inject } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneObject, Vec3 } from '../../core/models/scene';
import { radToDeg, degToRad, round3 } from '../../core/utils/transform-math';

type Axis = 0 | 1 | 2;

/**
 * Object properties for the selected object. Rotation is displayed in
 * degrees and stored as radians; position/scale are in meters.
 * All edits write straight into SceneStateService, which syncs the mesh.
 */
@Component({
  selector: 'app-properties-panel',
  imports: [FormsModule],
  template: `
    @if (state.selectedObject(); as obj) {
      <div class="props">
        <label class="field">
          <span>Name</span>
          <input type="text" [value]="obj.name" (change)="rename(obj, $any($event.target).value)" />
        </label>
        <div class="field"><span>Type</span><strong>{{ obj.type }}</strong></div>
        <div class="field"><span>ID</span><code class="id">{{ obj.id }}</code></div>

        <div class="group-title">Position (m)</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="0.1" [value]="obj.position[axis]"
                (change)="setVec(obj, 'position', axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Rotation (°)</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="5" [value]="deg(obj.rotation[axis])"
                (change)="setRotation(obj, axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Scale</div>
        <div class="vec3">
          @for (axis of axes; track axis) {
            <label> {{ axisLabels[axis] }}
              <input type="number" step="0.1" min="0" [value]="obj.scale[axis]"
                (change)="setVec(obj, 'scale', axis, $any($event.target).value)" />
            </label>
          }
        </div>

        <div class="group-title">Dimensions (m)</div>
        <div class="dims">
          @for (key of dimensionKeys(obj); track key) {
            <label> {{ key }}
              <input type="number" step="0.1" min="0.01" [value]="obj.dimensions[key]"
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
              <input type="color" [value]="obj.material.color" (input)="setColor(obj, $any($event.target).value)" />
              <code>{{ obj.material.color }}</code>
            </span>
          </label>
        }
        <label class="field">
          <span>Metalness {{ fmt(obj.material.metalness ?? 0.1) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.metalness ?? 0.1"
            (input)="setMaterial(obj, 'metalness', $any($event.target).value)" />
        </label>
        <label class="field">
          <span>Roughness {{ fmt(obj.material.roughness ?? 0.7) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.roughness ?? 0.7"
            (input)="setMaterial(obj, 'roughness', $any($event.target).value)" />
        </label>
        <label class="field">
          <span>Opacity {{ fmt(obj.material.opacity ?? 1) }}</span>
          <input type="range" min="0" max="1" step="0.05" [value]="obj.material.opacity ?? 1"
            (input)="setMaterial(obj, 'opacity', $any($event.target).value)" />
        </label>

        <label class="field check">
          <input type="checkbox" [checked]="obj.visible" (change)="state.toggleVisibility(obj.id)" />
          <span>Visible</span>
        </label>

        <button type="button" class="delete-btn" (click)="state.deleteObject(obj.id)">Delete object</button>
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
    .empty { color: var(--sm-text-faint); font-size: 12px; padding: 16px 12px; margin: 0; }
    .muted { color: var(--sm-text-faint); font-size: 12px; }
  `],
})
export class PropertiesPanelComponent {
  readonly state = inject(SceneStateService);
  readonly axes: Axis[] = [0, 1, 2];
  readonly axisLabels: Record<Axis, string> = { 0: 'X', 1: 'Y', 2: 'Z' };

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
    this.state.renameObject(obj.id, name);
  }

  setVec(obj: SceneObject, field: 'position' | 'scale', axis: Axis, raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value)) return;
    const vec: Vec3 = [...obj[field]];
    vec[axis] = round3(value);
    this.state.updateObject(obj.id, { [field]: vec });
  }

  setRotation(obj: SceneObject, axis: Axis, raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value)) return;
    const vec: Vec3 = [...obj.rotation];
    vec[axis] = round3(degToRad(value));
    this.state.updateObject(obj.id, { rotation: vec });
  }

  setDimension(obj: SceneObject, key: keyof SceneObject['dimensions'], raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value) || value <= 0) return;
    this.state.updateObject(obj.id, { dimensions: { ...obj.dimensions, [key]: round3(value) } });
  }

  setColor(obj: SceneObject, color: string): void {
    this.state.updateObject(obj.id, { material: { ...obj.material, color } });
  }

  setMaterial(obj: SceneObject, key: 'metalness' | 'roughness' | 'opacity', raw: string): void {
    const value = Number(raw);
    if (!Number.isFinite(value)) return;
    this.state.updateObject(obj.id, { material: { ...obj.material, [key]: value } });
  }
}

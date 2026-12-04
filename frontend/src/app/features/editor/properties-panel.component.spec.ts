import { TestBed } from '@angular/core/testing';
import { describe, expect, it, vi } from 'vitest';
import { PropertiesPanelComponent } from './properties-panel.component';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';
import { newEmptyScene } from '../../core/models/scene';

describe('PropertiesPanelComponent', () => {
  function setup() {
    const sync = {
      persistTransform: vi.fn(() => Promise.resolve()),
      persistObjectPatch: vi.fn(() => Promise.resolve()),
      deleteObject: vi.fn(() => Promise.resolve()),
      duplicateObject: vi.fn(() => Promise.resolve(null)),
    };
    const realtime = { agentRunActive: () => false };
    TestBed.configureTestingModule({
      imports: [PropertiesPanelComponent],
      providers: [
        { provide: SceneSyncService, useValue: sync },
        { provide: RealtimeService, useValue: realtime },
      ],
    });
    const state = TestBed.inject(SceneStateService);
    const scene = newEmptyScene('00000000-0000-4000-8000-000000000001', 'Props');
    scene.objects.push({
      id: 'obj-1',
      name: 'Box 1',
      type: 'box',
      position: [1, 0.5, 0],
      rotation: [Math.PI / 2, 0, 0],
      scale: [1, 1, 1],
      dimensions: { width: 1, height: 1, depth: 1 },
      material: { color: '#4a90d9', metalness: 0.1, roughness: 0.7, opacity: 1 },
      visible: true,
    });
    state.loadScene(scene);
    state.select('obj-1');
    const fixture = TestBed.createComponent(PropertiesPanelComponent);
    fixture.detectChanges();
    return { fixture, state, sync, realtime };
  }

  it('shows the selected object name and type', () => {
    const { fixture } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const nameInput = el.querySelector('input[type="text"]') as HTMLInputElement;
    expect(nameInput.value).toBe('Box 1');
    expect(el.textContent).toContain('box');
  });

  it('displays rotation in degrees while the state stores radians', () => {
    const { fixture, state } = setup();
    const el = fixture.nativeElement as HTMLElement;
    // Rotation inputs are the number inputs in the second .vec3 group.
    const vecGroups = el.querySelectorAll('.vec3');
    expect(vecGroups.length).toBe(3);
    const rotInputs = vecGroups[1].querySelectorAll('input');
    expect(Number(rotInputs[0].value)).toBeCloseTo(90, 5);
    expect(state.selectedObject()?.rotation[0]).toBeCloseTo(Math.PI / 2, 10);
  });

  it('writes a rotation edit back as radians', () => {
    const { fixture, state } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const rotInputs = el.querySelectorAll('.vec3')[1].querySelectorAll('input');
    const input = rotInputs[0] as HTMLInputElement;
    input.value = '180';
    input.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    // Stored value is rounded to 3 decimals (3.142) by the panel.
    expect(state.selectedObject()?.rotation[0]).toBeCloseTo(Math.PI, 2);
  });

  it('writes a position edit back in meters', () => {
    const { fixture, state } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const posInputs = el.querySelectorAll('.vec3')[0].querySelectorAll('input');
    const input = posInputs[0] as HTMLInputElement;
    input.value = '2.5';
    input.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(state.selectedObject()?.position[0]).toBe(2.5);
  });

  it('shows the empty state when nothing is selected', () => {
    const { fixture, state } = setup();
    state.select(null);
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('No object selected');
  });

  it('does not persist a position edit that changes nothing (double change event)', () => {
    const { fixture, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const posInputs = el.querySelectorAll('.vec3')[0].querySelectorAll('input');
    const input = posInputs[0] as HTMLInputElement;
    // Current X is 1; a change event carrying the same value (e.g. the
    // native blur change after a programmatic one) must not PATCH.
    input.value = '1';
    input.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(sync.persistTransform).not.toHaveBeenCalled();
  });

  it('does not persist a rename that changes nothing', () => {
    const { fixture, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const nameInput = el.querySelector('input[type="text"]') as HTMLInputElement;
    nameInput.value = 'Box 1';
    nameInput.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(sync.persistObjectPatch).not.toHaveBeenCalled();
  });

  it('persists a position edit to the server via PATCH, not just locally', () => {
    const { fixture, state, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const posInputs = el.querySelectorAll('.vec3')[0].querySelectorAll('input');
    const input = posInputs[0] as HTMLInputElement;
    input.value = '2.5';
    input.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(state.selectedObject()?.position[0]).toBe(2.5);
    expect(sync.persistTransform).toHaveBeenCalledWith(
      'obj-1',
      [2.5, 0.5, 0],
      [Math.PI / 2, 0, 0],
      [1, 1, 1],
    );
  });

  it('persists a rename to the server', () => {
    const { fixture, state, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const nameInput = el.querySelector('input[type="text"]') as HTMLInputElement;
    nameInput.value = 'Renamed Box';
    nameInput.dispatchEvent(new Event('change'));
    fixture.detectChanges();
    expect(state.selectedObject()?.name).toBe('Renamed Box');
    expect(sync.persistObjectPatch).toHaveBeenCalledWith('obj-1', { name: 'Renamed Box' });
  });

  it('persists a visibility toggle to the server', () => {
    const { fixture, state, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const checkbox = el.querySelector('input[type="checkbox"]') as HTMLInputElement;
    checkbox.click();
    fixture.detectChanges();
    expect(state.selectedObject()?.visible).toBe(false);
    expect(sync.persistObjectPatch).toHaveBeenCalledWith('obj-1', { visible: false });
  });

  it('offers a Duplicate button that duplicates the selected object', () => {
    const { fixture, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const duplicateBtn = [...el.querySelectorAll('button')].find((b) =>
      b.textContent?.includes('Duplicate object'),
    ) as HTMLButtonElement;
    expect(duplicateBtn).toBeDefined();
    duplicateBtn.click();
    expect(sync.duplicateObject).toHaveBeenCalledWith('obj-1');
  });

  it('deletes via the sync service so the server removes the object', () => {
    const { fixture, sync } = setup();
    const el = fixture.nativeElement as HTMLElement;
    const deleteBtn = [...el.querySelectorAll('button')].find((b) =>
      b.textContent?.includes('Delete object'),
    ) as HTMLButtonElement;
    deleteBtn.click();
    expect(sync.deleteObject).toHaveBeenCalledWith('obj-1');
  });
});

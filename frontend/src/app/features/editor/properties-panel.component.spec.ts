import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { PropertiesPanelComponent } from './properties-panel.component';
import { SceneStateService } from '../../core/services/scene-state.service';
import { newEmptyScene } from '../../core/models/scene';

describe('PropertiesPanelComponent', () => {
  function setup() {
    TestBed.configureTestingModule({ imports: [PropertiesPanelComponent] });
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
    return { fixture, state };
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
});

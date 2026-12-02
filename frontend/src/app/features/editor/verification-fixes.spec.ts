import { TestBed } from '@angular/core/testing';
import { describe, expect, it } from 'vitest';
import { of } from 'rxjs';
import { RoomBuilderComponent } from './room-builder.component';
import { AssetLibraryComponent, isRealThumbnailUrl } from './asset-library.component';
import { ValidationPanelComponent } from './validation-panel.component';
import { AssetDefinition } from '../../core/assets/asset-catalog';
import { ApiService } from '../../core/services/api.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';

const HEX = /^#[0-9a-fA-F]{6}$/;

function asset(overrides: Partial<AssetDefinition>): AssetDefinition {
  return {
    id: 'sofa',
    name: 'Sofa',
    category: 'Seating',
    description: 'A sofa',
    tags: [],
    dimensions: { width: 2, height: 1, depth: 0.9 },
    thumbnail: null,
    pivot: 'center',
    license: 'CC0',
    ...overrides,
  } as AssetDefinition;
}

describe('Day 2 verification fixes', () => {
  describe('RoomBuilderComponent defaults', () => {
    it('ships hex-colour defaults the backend validator accepts', () => {
      TestBed.configureTestingModule({
        imports: [RoomBuilderComponent],
        providers: [{ provide: SceneSyncService, useValue: {} }],
      });
      const fixture = TestBed.createComponent(RoomBuilderComponent);
      fixture.detectChanges();
      const cmp = fixture.componentInstance;
      expect(cmp.floorMaterial()).toMatch(HEX);
      expect(cmp.wallMaterial()).toMatch(HEX);
      expect(cmp.floorMaterial()).toBe('#9c7b54');
      expect(cmp.wallMaterial()).toBe('#ddd6c9');
    });

    it('labels the material inputs as hex colours', () => {
      TestBed.configureTestingModule({
        imports: [RoomBuilderComponent],
        providers: [{ provide: SceneSyncService, useValue: {} }],
      });
      const fixture = TestBed.createComponent(RoomBuilderComponent);
      fixture.detectChanges();
      const text = (fixture.nativeElement as HTMLElement).textContent ?? '';
      expect(text).toContain('hex colour');
      const inputs = (fixture.nativeElement as HTMLElement).querySelectorAll('input[placeholder="#rrggbb"]');
      expect(inputs.length).toBe(2);
    });
  });

  describe('isRealThumbnailUrl / thumbnailFor', () => {
    it('rejects procedural:* tokens and accepts http(s) and data: URLs', () => {
      expect(isRealThumbnailUrl('procedural:sofa')).toBe(false);
      expect(isRealThumbnailUrl(null)).toBe(false);
      expect(isRealThumbnailUrl(undefined)).toBe(false);
      expect(isRealThumbnailUrl('https://example.com/sofa.png')).toBe(true);
      expect(isRealThumbnailUrl('data:image/png;base64,AAAA')).toBe(true);
    });

    function setupLibrary() {
      TestBed.configureTestingModule({
        imports: [AssetLibraryComponent],
        providers: [
          { provide: ApiService, useValue: { listAssets: () => of([]) } },
          { provide: SceneSyncService, useValue: {} },
        ],
      });
      const fixture = TestBed.createComponent(AssetLibraryComponent);
      fixture.detectChanges();
      return fixture.componentInstance;
    }

    it('prefers the locally rendered data URL over a procedural:* server token', () => {
      const cmp = setupLibrary();
      cmp.thumbUrls.set({ sofa: 'data:image/png;base64,LOCAL' });
      expect(cmp.thumbnailFor(asset({ thumbnail: 'procedural:sofa' }))).toBe('data:image/png;base64,LOCAL');
    });

    it('returns null for a procedural:* token with no local render', () => {
      const cmp = setupLibrary();
      expect(cmp.thumbnailFor(asset({ thumbnail: 'procedural:sofa' }))).toBeNull();
    });

    it('uses a real server URL when no local render exists', () => {
      const cmp = setupLibrary();
      expect(cmp.thumbnailFor(asset({ thumbnail: 'https://example.com/sofa.png' }))).toBe(
        'https://example.com/sofa.png',
      );
    });
  });

  describe('ValidationPanelComponent suggestionFor', () => {
    function setupPanel() {
      TestBed.configureTestingModule({
        imports: [ValidationPanelComponent],
        providers: [{ provide: SceneSyncService, useValue: {} }],
      });
      const fixture = TestBed.createComponent(ValidationPanelComponent);
      fixture.detectChanges();
      return fixture.componentInstance;
    }

    it('matches a suggestion via the issue objectIds[] array', () => {
      const cmp = setupPanel();
      cmp.serverResult.set({
        status: 'INVALID',
        issues: [
          {
            message: "Objects 'Sofa' and 'Coffee table' intersect by 0.5 m.",
            objectIds: ['obj-sofa', 'obj-table'],
            severity: 'ERROR',
          },
        ],
        suggestions: [
          { objectId: 'obj-table', position: [3, 0.5, 2] },
          { objectId: 'obj-sofa', position: [1, 0.5, 1] },
        ],
      });
      const found = cmp.suggestionFor({
        message: "Objects 'Sofa' and 'Coffee table' intersect by 0.5 m.",
        objectIds: ['obj-sofa', 'obj-table'],
      });
      expect(found).toEqual({ objectId: 'obj-table', position: [3, 0.5, 2] });
    });

    it('returns null when no suggestion covers any object in the issue', () => {
      const cmp = setupPanel();
      cmp.serverResult.set({
        status: 'INVALID',
        issues: [{ message: 'Collision', objectIds: ['obj-a', 'obj-b'] }],
        suggestions: [{ objectId: 'obj-other', position: [0, 0, 0] }],
      });
      expect(cmp.suggestionFor({ message: 'Collision', objectIds: ['obj-a', 'obj-b'] })).toBeNull();
    });

    it('still matches a legacy singular objectId when objectIds is absent', () => {
      const cmp = setupPanel();
      cmp.serverResult.set({
        status: 'INVALID',
        issues: [{ message: 'Out of bounds', objectId: 'obj-x' }],
        suggestions: [{ objectId: 'obj-x', position: [1, 0.5, 1] }],
      });
      expect(cmp.suggestionFor({ message: 'Out of bounds', objectId: 'obj-x' })).toEqual({
        objectId: 'obj-x',
        position: [1, 0.5, 1],
      });
    });
  });
});

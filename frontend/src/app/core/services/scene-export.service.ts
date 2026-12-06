import { inject, Injectable } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { firstValueFrom } from 'rxjs';
import { ApiService } from './api.service';
import { SceneStateService } from './scene-state.service';
import { SceneSyncService } from './scene-sync.service';
import { Scene } from '../models/scene';

/** File-safe scene name for downloads: letters, digits, dashes, underscores. */
export function sceneDownloadName(scene: Scene, ext: string): string {
  const base = (scene.name || 'scene').trim().replace(/[^a-zA-Z0-9-_]+/g, '-').replace(/^-+|-+$/g, '') || 'scene';
  return `${base}-rev${scene.revision}.${ext}`;
}

/**
 * Scene export / import. Downloads are plain browser downloads (anchor
 * + object URL); import goes through the backend's validated import
 * endpoint — never a client-side-only validation + PUT save, so an
 * invalid file is rejected by the server's schema and spatial checks.
 */
@Injectable({ providedIn: 'root' })
export class SceneExportService {
  private readonly api = inject(ApiService);
  private readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);

  /** Download a blob under the given filename via a temporary anchor. */
  downloadBlob(blob: Blob, filename: string): void {
    const url = URL.createObjectURL(blob);
    try {
      const anchor = document.createElement('a');
      anchor.href = url;
      anchor.download = filename;
      document.body.appendChild(anchor);
      anchor.click();
      anchor.remove();
    } finally {
      // Revoke after the click has been dispatched; the download itself
      // is already queued by the browser.
      setTimeout(() => URL.revokeObjectURL(url), 1000);
    }
  }

  /** Download a data URL (e.g. a PNG screenshot) under the given filename. */
  downloadDataUrl(dataUrl: string, filename: string): void {
    const anchor = document.createElement('a');
    anchor.href = dataUrl;
    anchor.download = filename;
    document.body.appendChild(anchor);
    anchor.click();
    anchor.remove();
  }

  /** Download the current scene document as formatted JSON. */
  exportSceneJson(scene: Scene): void {
    const text = JSON.stringify(scene, null, 2);
    this.downloadBlob(new Blob([text], { type: 'application/json' }), sceneDownloadName(scene, 'json'));
  }

  /**
   * Import a .json scene file: parse it, then POST it to the backend's
   * validated import endpoint with the current revision as the
   * `?expectedRevision=` query parameter (never in the body — the body
   * IS the document and the schema forbids extra fields). The POST runs
   * through the serial mutation queue so it cannot race an in-flight
   * edit, and the undo/redo history is updated from the new version
   * row like any other edit. Returns the imported scene (loaded into
   * local state — the authoritative server response) on success.
   * Throws an Error with a plain message on every failure — malformed
   * JSON, a wrong shape, a 400 from the backend's validation (the
   * server's message verbatim), a stale 409, or an active-run 409.
   * Nothing is applied locally on failure: the current scene is
   * untouched.
   */
  async importSceneFile(file: File): Promise<Scene> {
    const sceneId = this.sync.getSceneId();
    if (!sceneId) throw new Error('No scene is open — cannot import.');
    let text: string;
    try {
      text = await file.text();
    } catch {
      throw new Error(`Could not read ${file.name}.`);
    }
    let document: unknown;
    try {
      document = JSON.parse(text);
    } catch {
      throw new Error(`${file.name} is not valid JSON — nothing was imported.`);
    }
    if (!document || typeof document !== 'object' || Array.isArray(document)) {
      throw new Error(`${file.name} is not a scene document (expected a JSON object) — nothing was imported.`);
    }
    const doc = document as Record<string, unknown>;
    if ('objects' in doc && !Array.isArray(doc['objects'])) {
      throw new Error(`${file.name} is not a scene document ("objects" must be an array) — nothing was imported.`);
    }
    try {
      const imported = await this.sync.runMutation(() =>
        firstValueFrom(this.api.importScene(sceneId, document, this.state.revision())),
      );
      this.state.loadScene(imported);
      return imported;
    } catch (err) {
      throw new Error(this.importErrorMessage(err, file.name));
    }
  }

  /**
   * Plain-language error for an import failure. The server's own
   * message is shown verbatim for 400 (validation) and 409 (stale
   * revision / active agent run) — it names the failed check and, for
   * a stale revision, the current revision.
   */
  private importErrorMessage(err: unknown, filename: string): string {
    if (err instanceof HttpErrorResponse) {
      const message = (err.error as { message?: unknown } | null)?.message;
      if ((err.status === 400 || err.status === 409) && typeof message === 'string' && message) {
        return message;
      }
      if (err.status === 400) {
        return `Import rejected: the file failed validation. Nothing was imported.`;
      }
      if (err.status === 404) {
        return `Import failed — the scene was not found on the server. Nothing was imported.`;
      }
      if (err.status === 0) {
        return `Import failed — cannot reach the backend at localhost:8080. Nothing was imported.`;
      }
      return `Import failed — the server returned an error (${err.status}). Nothing was imported.`;
    }
    return err instanceof Error ? err.message : `Could not import ${filename}. Nothing was imported.`;
  }
}

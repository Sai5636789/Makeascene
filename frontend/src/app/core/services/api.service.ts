import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { catchError, map, Observable, of, timeout } from 'rxjs';
import { Project, Scene, SceneObject, SceneSummary, Vec3 } from '../models/scene';

export type BackendStatus = 'unknown' | 'connected' | 'unreachable';

function unwrapList<T>(body: unknown): T[] {
  if (Array.isArray(body)) return body as T[];
  if (body && typeof body === 'object') {
    const obj = body as Record<string, unknown>;
    for (const key of ['data', 'projects', 'scenes', 'items']) {
      if (Array.isArray(obj[key])) return obj[key] as T[];
    }
  }
  return [];
}

function unwrapOne<T>(body: unknown): T {
  if (body && typeof body === 'object' && 'data' in (body as Record<string, unknown>)) {
    const data = (body as Record<string, unknown>)['data'];
    if (data && typeof data === 'object') return data as T;
  }
  return body as T;
}

export interface AssetDto {
  id: string;
  name: string;
  category: string;
  description: string;
  tags: string[];
  dimensions: { width: number; height: number; depth: number };
  thumbnail: string | null;
  pivot: string;
  license: string;
}

export interface RoomRequest {
  expectedRevision: number;
  width: number;
  depth: number;
  height: number;
  wallThickness: number;
  floorMaterial: string;
  wallMaterial: string;
}

export interface RoomResponse {
  objectIds: string[];
  room: unknown;
  revision: number;
}

export interface ObjectMutationResponse {
  object: SceneObject;
  revision: number;
}

export interface ValidationIssueDto {
  message: string;
  objectId?: string;
  /** Objects involved in the issue — the backend reports these, not a singular objectId. */
  objectIds?: string[];
  severity?: string;
  /** Human-readable fix the user (or the app) can apply. */
  suggestedCorrection?: string;
  suggestion?: string;
}

export interface ValidationSuggestionDto {
  objectId?: string;
  message?: string;
  /** Suggested new position for the object, when the backend offers one. */
  position?: Vec3;
  suggestedPosition?: Vec3;
}

export interface ServerValidationResult {
  status: 'VALID' | 'WARNING' | 'INVALID';
  issues: ValidationIssueDto[];
  suggestions: ValidationSuggestionDto[];
}

/** One checkpoint (scene version) as listed by GET .../versions: metadata only. */
export interface SceneVersionMeta {
  id: string;
  sceneId: string;
  revision: number;
  objectCount: number;
  createdAt: string;
}

function unwrapMutation(body: unknown): ObjectMutationResponse {
  const res = unwrapOne<{ object: SceneObject; revision: number }>(body);
  if (!res || !res.object || typeof res.revision !== 'number') {
    throw new Error('Unexpected object-mutation response from backend.');
  }
  return res;
}

function unwrapRoom(body: unknown): RoomResponse {
  const res = unwrapOne<RoomResponse>(body);
  if (!res || !Array.isArray(res.objectIds) || typeof res.revision !== 'number') {
    throw new Error('Unexpected room response from backend.');
  }
  return res;
}

interface SceneResponse {
  id: string;
  projectId: string;
  name: string;
  revision: number;
  /** The full scene document, per shared-contracts/scene-schema.json. */
  state: Scene;
  createdAt?: string;
  updatedAt?: string;
}

/** Extract the scene document from a SceneResponse envelope. */
function sceneFromResponse(body: unknown): Scene {
  const res = unwrapOne<SceneResponse>(body);
  if (!res || typeof res !== 'object' || !res.state) {
    throw new Error('Unexpected scene response from backend.');
  }
  return res.state as Scene;
}

/**
 * Extract the scene document from an import response: a SceneResponse
 * envelope ({state}) or a bare scene document ({sceneId, objects, ...}).
 * Throws when neither shape is present.
 */
function sceneFromImportResponse(body: unknown): Scene {
  if (body && typeof body === 'object') {
    const obj = body as Record<string, unknown>;
    const state = (obj['data'] as Record<string, unknown> | undefined)?.['state'] ?? obj['state'];
    if (state && typeof state === 'object') return state as Scene;
    if (typeof obj['sceneId'] === 'string' && Array.isArray(obj['objects'])) {
      return body as Scene;
    }
  }
  throw new Error('Unexpected scene-import response from backend.');
}

function summariesFromResponse(body: unknown): SceneSummary[] {
  return unwrapList<SceneResponse>(body).map((r) => ({
    id: r.id,
    sceneId: r.state?.sceneId ?? r.id,
    name: r.name,
    revision: r.revision,
  }));
}

/**
 * Talks to the real backend only — no stub or mock data anywhere.
 * In dev, /api is proxied to http://localhost:8080 (proxy.conf.json).
 *
 * Endpoint contract (verified against the Day 1 backend controllers):
 *   POST /api/v1/auth/login | /api/v1/auth/register  (flat AuthResponse: {token, userId, email, displayName})
 *   GET  /api/v1/projects, POST /api/v1/projects
 *   GET  /api/v1/projects/:projectId/scenes, POST /api/v1/projects/:projectId/scenes
 *   GET  /api/v1/projects/:projectId/scenes/:sceneId
 *   PUT  /api/v1/projects/:projectId/scenes/:sceneId  (body = full scene doc; revision must
 *         equal the stored revision; server increments it and returns SceneResponse)
 *   GET  /api/v1/health
 * Scene endpoints return a SceneResponse envelope {id, projectId, name,
 * revision, state, ...} — the scene document lives in `state`, not at the
 * top level. This service unwraps it.
 */
@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  private readonly statusSignal = signal<BackendStatus>('unknown');
  readonly backendStatus = this.statusSignal.asReadonly();

  /** Probe backend health; updates the shared status signal. */
  checkBackend(): Observable<boolean> {
    return this.http.get('/api/v1/health', { responseType: 'text' }).pipe(
      timeout(5000),
      map(() => {
        this.statusSignal.set('connected');
        return true;
      }),
      catchError(() =>
        this.http.get('/actuator/health').pipe(
          timeout(5000),
          map(() => {
            this.statusSignal.set('connected');
            return true;
          }),
          catchError(() => {
            this.statusSignal.set('unreachable');
            return of(false);
          }),
        ),
      ),
    );
  }

  markUnreachable(): void {
    this.statusSignal.set('unreachable');
  }

  listProjects(): Observable<Project[]> {
    return this.http
      .get<unknown>('/api/v1/projects')
      .pipe(map((body) => unwrapList<Project>(body)), catchError((e) => this.fail(e)));
  }

  createProject(name: string, description: string): Observable<Project> {
    return this.http
      .post<unknown>('/api/v1/projects', { name, description })
      .pipe(map((body) => unwrapOne<Project>(body)), catchError((e) => this.fail(e)));
  }

  listScenes(projectId: string): Observable<SceneSummary[]> {
    return this.http
      .get<unknown>(`/api/v1/projects/${projectId}/scenes`)
      .pipe(map((body) => summariesFromResponse(body)), catchError((e) => this.fail(e)));
  }

  createScene(projectId: string, name: string): Observable<Scene> {
    return this.http
      .post<unknown>(`/api/v1/projects/${projectId}/scenes`, { name })
      .pipe(map((body) => sceneFromResponse(body)), catchError((e) => this.fail(e)));
  }

  /** Nested scene route: GET /api/v1/projects/:projectId/scenes/:sceneId. */
  getScene(projectId: string, sceneId: string): Observable<Scene> {
    return this.http
      .get<unknown>(`/api/v1/projects/${projectId}/scenes/${sceneId}`)
      .pipe(map((body) => sceneFromResponse(body)), catchError((e) => this.fail(e)));
  }

  /**
   * PUT the full scene document. The body revision must equal the stored
   * revision; the server increments it and returns the saved document.
   * Nested route: PUT /api/v1/projects/:projectId/scenes/:sceneId.
   */
  saveScene(projectId: string, scene: Scene): Observable<Scene> {
    return this.http
      .put<unknown>(`/api/v1/projects/${projectId}/scenes/${scene.sceneId}`, scene)
      .pipe(map((body) => sceneFromResponse(body)), catchError((e) => this.fail(e)));
  }

  // --- Scene-object / room / asset endpoints (flat /api/v1/scenes routes) ---

  /** GET /api/v1/assets — the procedural catalog (same 15 assets as the local catalog). */
  listAssets(): Observable<AssetDto[]> {
    return this.http
      .get<unknown>('/api/v1/assets')
      .pipe(map((body) => unwrapList<AssetDto>(body)), catchError((e) => this.fail(e)));
  }

  /** GET /api/v1/assets/:id — one catalog asset. */
  getAsset(id: string): Observable<AssetDto> {
    return this.http
      .get<unknown>(`/api/v1/assets/${id}`)
      .pipe(map((body) => unwrapOne<AssetDto>(body)), catchError((e) => this.fail(e)));
  }

  /** POST /api/v1/scenes/:sceneId/room — create a room (floor + walls). */
  createRoom(sceneId: string, req: RoomRequest): Observable<RoomResponse> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/room`, req)
      .pipe(map((body) => unwrapRoom(body)), catchError((e) => this.fail(e)));
  }

  /** POST /api/v1/scenes/:sceneId/objects — add one object. */
  addSceneObject(sceneId: string, expectedRevision: number, object: SceneObject): Observable<ObjectMutationResponse> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/objects`, { expectedRevision, object })
      .pipe(map((body) => unwrapMutation(body)), catchError((e) => this.fail(e)));
  }

  /** PATCH /api/v1/scenes/:sceneId/objects/:objectId — partial object update. */
  patchSceneObject(
    sceneId: string,
    objectId: string,
    expectedRevision: number,
    patch: Partial<SceneObject>,
  ): Observable<ObjectMutationResponse> {
    return this.http
      .patch<unknown>(`/api/v1/scenes/${sceneId}/objects/${objectId}`, { expectedRevision, ...patch })
      .pipe(map((body) => unwrapMutation(body)), catchError((e) => this.fail(e)));
  }

  /** DELETE /api/v1/scenes/:sceneId/objects/:objectId — remove one object. */
  deleteSceneObject(sceneId: string, objectId: string, expectedRevision: number): Observable<{ revision: number }> {
    return this.http
      .delete<unknown>(`/api/v1/scenes/${sceneId}/objects/${objectId}`, { body: { expectedRevision } })
      .pipe(
        map((body) => {
          const res = unwrapOne<{ revision: number }>(body);
          if (!res || typeof res.revision !== 'number') {
            throw new Error('Unexpected object-delete response from backend.');
          }
          return res;
        }),
        catchError((e) => this.fail(e)),
      );
  }

  /** POST /api/v1/scenes/:sceneId/validate — server-side scene validation. */
  validateScene(sceneId: string): Observable<ServerValidationResult> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/validate`, {})
      .pipe(map((body) => unwrapOne<ServerValidationResult>(body)), catchError((e) => this.fail(e)));
  }

  // --- Scene versions (checkpoints) + scene import ---

  /**
   * GET /api/v1/scenes/:sceneId/versions — checkpoint metadata, newest
   * first. Plain JSON array (no envelope).
   */
  listVersions(sceneId: string): Observable<SceneVersionMeta[]> {
    return this.http
      .get<unknown>(`/api/v1/scenes/${sceneId}/versions`)
      .pipe(map((body) => unwrapList<SceneVersionMeta>(body)), catchError((e) => this.fail(e)));
  }

  /**
   * POST /api/v1/scenes/:sceneId/versions/:versionId/restore — restores
   * that version's state as a NEW revision (history is append-only).
   * Requires the current expectedRevision; stale → 409, active agent
   * run → 409. Returns the restored scene (SceneResponse envelope).
   */
  restoreVersion(sceneId: string, versionId: string, expectedRevision: number): Observable<Scene> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/versions/${versionId}/restore`, { expectedRevision })
      .pipe(map((body) => sceneFromResponse(body)), catchError((e) => this.fail(e)));
  }

  /**
   * POST /api/v1/scenes/:sceneId/import?expectedRevision={n} — replaces
   * the scene's content with an imported scene document, after the
   * backend validates it twice (JSON schema first, then spatial).
   * The body IS the complete scene document, exactly as an export
   * produces; expectedRevision is a REQUIRED query parameter, never in
   * the body (the schema forbids extra fields). The document's own
   * sceneId/name/revision are ignored and forced to the target scene.
   * Success → 200 SceneResponse (revision +1); schema or spatial
   * failure → 400 with a message naming the check; stale → 409
   * STALE_REVISION; active agent run → 409 ACTIVE_AGENT_RUN.
   */
  importScene(sceneId: string, document: unknown, expectedRevision: number): Observable<Scene> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/import?expectedRevision=${expectedRevision}`, document)
      .pipe(map((body) => sceneFromImportResponse(body)), catchError((e) => this.fail(e)));
  }

  private fail(err: unknown): Observable<never> {
    // Only a network failure (status 0) means the backend is unreachable.
    // A 4xx/5xx is a response from a live backend, so the status dot must
    // not flip to "unreachable" just because one endpoint errored.
    if (err instanceof HttpErrorResponse && err.status === 0) {
      this.statusSignal.set('unreachable');
    }
    throw err;
  }
}

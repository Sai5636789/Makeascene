import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable, signal } from '@angular/core';
import { catchError, map, Observable, of, timeout } from 'rxjs';
import { Project, Scene, SceneSummary } from '../models/scene';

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

  private fail(err: unknown): Observable<never> {
    if (err instanceof HttpErrorResponse && (err.status === 0 || err.status >= 500)) {
      this.statusSignal.set('unreachable');
    }
    throw err;
  }
}

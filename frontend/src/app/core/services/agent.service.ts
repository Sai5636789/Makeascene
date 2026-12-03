import { HttpClient, HttpErrorResponse } from '@angular/common/http';
import { inject, Injectable } from '@angular/core';
import { catchError, map, Observable, throwError } from 'rxjs';
import { ApiService } from './api.service';

export type AgentRunStatus =
  | 'QUEUED'
  | 'RUNNING'
  | 'VALIDATING'
  | 'COMPLETED'
  | 'FAILED'
  | 'CANCELLED'
  | 'PARTIALLY_COMPLETED';

export const AGENT_TERMINAL_STATUSES: readonly AgentRunStatus[] = [
  'COMPLETED',
  'FAILED',
  'CANCELLED',
  'PARTIALLY_COMPLETED',
];

export function isAgentRunTerminal(status: AgentRunStatus): boolean {
  return (AGENT_TERMINAL_STATUSES as readonly string[]).includes(status);
}

/** True when the run failed because Ollama is not reachable on this machine. */
export function isOllamaUnavailableError(error: string | null | undefined): boolean {
  return !!error && error.toLowerCase().includes('ollama is unavailable');
}

export interface AgentRun {
  id: string;
  sceneId: string;
  projectId: string;
  status: AgentRunStatus;
  prompt: string;
  summary: string | null;
  error: string | null;
  toolCallCount: number;
  durationMs: number | null;
  createdAt: string;
  updatedAt: string;
  startedAt?: string | null;
  finishedAt?: string | null;
}

export interface AgentToolCall {
  id: string;
  toolName: string;
  arguments: Record<string, unknown>;
  result: unknown;
  status: 'OK' | 'ERROR';
  durationMs: number | null;
  error: string | null;
  createdAt: string;
}

/** "850 ms" / "12.4 s" / "1m 23s" — durations the backend reports in milliseconds. */
export function formatDurationMs(durationMs: number | null | undefined): string {
  if (durationMs === null || durationMs === undefined) return '—';
  if (durationMs < 1000) return `${Math.round(durationMs)} ms`;
  const seconds = durationMs / 1000;
  if (seconds < 60) return `${seconds.toFixed(1)} s`;
  const minutes = Math.floor(seconds / 60);
  const rest = Math.round(seconds % 60);
  return `${minutes}m ${rest}s`;
}

function unwrapOne<T>(body: unknown): T {
  if (body && typeof body === 'object' && 'data' in (body as Record<string, unknown>)) {
    const data = (body as Record<string, unknown>)['data'];
    if (data && typeof data === 'object') return data as T;
  }
  return body as T;
}

function unwrapList<T>(body: unknown): T[] {
  if (Array.isArray(body)) return body as T[];
  if (body && typeof body === 'object') {
    const obj = body as Record<string, unknown>;
    for (const key of ['data', 'items', 'toolCalls']) {
      if (Array.isArray(obj[key])) return obj[key] as T[];
    }
  }
  return [];
}

/**
 * Agent-run API. Talks to the real backend only — no stub or mock data.
 * The JWT is attached by the shared auth interceptor (same as every other
 * /api call); only a network failure (status 0) marks the backend
 * unreachable, mirroring ApiService.
 *
 *   POST /api/v1/scenes/:sceneId/agent-runs  {prompt}  → 202 AgentRun
 *   GET  /api/v1/agent-runs/:runId                      → AgentRun
 *   POST /api/v1/agent-runs/:runId/cancel               → AgentRun (409 if terminal)
 *   GET  /api/v1/agent-runs/:runId/tools                → AgentToolCall[]
 *
 * When Ollama is down the backend ends the run FAILED with an error
 * starting "Ollama is unavailable" — that error is surfaced verbatim,
 * never replaced with a fake "working" status.
 */
@Injectable({ providedIn: 'root' })
export class AgentService {
  private readonly http = inject(HttpClient);
  private readonly api = inject(ApiService);

  /** Start a run for a scene. The backend answers 202 with status QUEUED. */
  startRun(sceneId: string, prompt: string): Observable<AgentRun> {
    return this.http
      .post<unknown>(`/api/v1/scenes/${sceneId}/agent-runs`, { prompt })
      .pipe(
        map((body) => unwrapOne<AgentRun>(body)),
        catchError((e) => this.fail(e)),
      );
  }

  /** Current state of one run (includes startedAt/finishedAt once set). */
  getRun(runId: string): Observable<AgentRun> {
    return this.http
      .get<unknown>(`/api/v1/agent-runs/${runId}`)
      .pipe(
        map((body) => unwrapOne<AgentRun>(body)),
        catchError((e) => this.fail(e)),
      );
  }

  /** Cancel an active run. 409 when the run is already terminal. */
  cancelRun(runId: string): Observable<AgentRun> {
    return this.http
      .post<unknown>(`/api/v1/agent-runs/${runId}/cancel`, {})
      .pipe(
        map((body) => unwrapOne<AgentRun>(body)),
        catchError((e) => this.fail(e)),
      );
  }

  /** Tool calls recorded for a run, in the order the agent made them. */
  getRunTools(runId: string): Observable<AgentToolCall[]> {
    return this.http
      .get<unknown>(`/api/v1/agent-runs/${runId}/tools`)
      .pipe(
        map((body) => unwrapList<AgentToolCall>(body)),
        catchError((e) => this.fail(e)),
      );
  }

  private fail(err: unknown): Observable<never> {
    if (err instanceof HttpErrorResponse && err.status === 0) {
      this.api.markUnreachable();
    }
    return throwError(() => err);
  }
}

import { TestBed } from '@angular/core/testing';
import { HttpErrorResponse } from '@angular/common/http';
import { provideHttpClient } from '@angular/common/http';
import { HttpTestingController, provideHttpClientTesting } from '@angular/common/http/testing';
import { describe, expect, it, vi } from 'vitest';
import { firstValueFrom } from 'rxjs';
import {
  AgentRun,
  AgentService,
  AgentToolCall,
  formatDurationMs,
  isAgentRunTerminal,
  isOllamaUnavailableError,
} from './agent.service';
import { ApiService } from './api.service';

function queuedRun(): AgentRun {
  return {
    id: 'run-1',
    sceneId: 'scene-1',
    projectId: 'project-1',
    status: 'QUEUED',
    prompt: 'Create a living room',
    summary: null,
    error: null,
    toolCallCount: 0,
    durationMs: null,
    createdAt: '2026-11-30T00:00:00Z',
    updatedAt: '2026-11-30T00:00:00Z',
  };
}

function setup() {
  const api = { markUnreachable: vi.fn() };
  TestBed.configureTestingModule({
    providers: [provideHttpClient(), provideHttpClientTesting(), { provide: ApiService, useValue: api }],
  });
  const service = TestBed.inject(AgentService);
  const http = TestBed.inject(HttpTestingController);
  return { service, http, api };
}

describe('AgentService', () => {
  it('startRun POSTs the prompt and returns the QUEUED run', async () => {
    const { service, http } = setup();
    const promise = firstValueFrom(service.startRun('scene-1', 'Create a living room'));
    const req = http.expectOne('/api/v1/scenes/scene-1/agent-runs');
    expect(req.request.method).toBe('POST');
    expect(req.request.body).toEqual({ prompt: 'Create a living room' });
    req.flush(queuedRun());
    const run = await promise;
    expect(run.status).toBe('QUEUED');
    expect(run.toolCallCount).toBe(0);
    http.verify();
  });

  it('polls QUEUED → RUNNING → COMPLETED through getRun', async () => {
    const { service, http } = setup();
    const running = { ...queuedRun(), status: 'RUNNING' as const, toolCallCount: 2 };
    const completed = {
      ...queuedRun(),
      status: 'COMPLETED' as const,
      summary: 'Built a living room with a sofa, coffee table and TV.',
      toolCallCount: 3,
      durationMs: 12400,
      finishedAt: '2026-11-30T00:00:12Z',
    };
    const first = firstValueFrom(service.getRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1').flush(running);
    expect((await first).status).toBe('RUNNING');

    const second = firstValueFrom(service.getRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1').flush(completed);
    const done = await second;
    expect(done.status).toBe('COMPLETED');
    expect(done.summary).toContain('living room');
    expect(done.durationMs).toBe(12400);
    expect(isAgentRunTerminal(done.status)).toBe(true);
    expect(isAgentRunTerminal('RUNNING')).toBe(false);
    http.verify();
  });

  it('getRunTools returns the tool calls in order', async () => {
    const { service, http } = setup();
    const tools: AgentToolCall[] = [
      {
        id: 'tool-1',
        toolName: 'create_room',
        arguments: { width: 6, depth: 5 },
        result: { objectIds: ['floor'] },
        status: 'OK',
        durationMs: 120,
        error: null,
        createdAt: '2026-11-30T00:00:01Z',
      },
      {
        id: 'tool-2',
        toolName: 'add_object',
        arguments: { assetId: 'sofa' },
        result: { objectId: 'sofa-1' },
        status: 'OK',
        durationMs: 340,
        error: null,
        createdAt: '2026-11-30T00:00:02Z',
      },
    ];
    const promise = firstValueFrom(service.getRunTools('run-1'));
    const req = http.expectOne('/api/v1/agent-runs/run-1/tools');
    expect(req.request.method).toBe('GET');
    req.flush(tools);
    const got = await promise;
    expect(got.map((t) => t.toolName)).toEqual(['create_room', 'add_object']);
    http.verify();
  });

  it('cancelRun POSTs cancel and returns the CANCELLED run', async () => {
    const { service, http } = setup();
    const promise = firstValueFrom(service.cancelRun('run-1'));
    const req = http.expectOne('/api/v1/agent-runs/run-1/cancel');
    expect(req.request.method).toBe('POST');
    req.flush({ ...queuedRun(), status: 'CANCELLED' as const });
    expect((await promise).status).toBe('CANCELLED');
    http.verify();
  });

  it('cancelRun surfaces a 409 when the run is already terminal', async () => {
    const { service, http } = setup();
    const promise = firstValueFrom(service.cancelRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1/cancel').flush(
      { message: 'Run is already terminal' },
      { status: 409, statusText: 'Conflict' },
    );
    await expect(promise).rejects.toMatchObject({ status: 409 });
    http.verify();
  });

  it('reports a FAILED run whose error says Ollama is unavailable, verbatim', async () => {
    const { service, http } = setup();
    const failed: AgentRun = {
      ...queuedRun(),
      status: 'FAILED',
      error: 'Ollama is unavailable: connection refused at http://localhost:11434',
      toolCallCount: 0,
      durationMs: 850,
      finishedAt: '2026-11-30T00:00:01Z',
    };
    const promise = firstValueFrom(service.getRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1').flush(failed);
    const run = await promise;
    expect(run.status).toBe('FAILED');
    expect(run.error).toBe('Ollama is unavailable: connection refused at http://localhost:11434');
    expect(isOllamaUnavailableError(run.error)).toBe(true);
    expect(isOllamaUnavailableError('Something else broke')).toBe(false);
    expect(isOllamaUnavailableError(null)).toBe(false);
    http.verify();
  });

  it('marks the backend unreachable only on a network failure (status 0)', async () => {
    const { service, http, api } = setup();
    const promise = firstValueFrom(service.getRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1').error(new ProgressEvent('error'));
    await expect(promise).rejects.toBeInstanceOf(HttpErrorResponse);
    expect(api.markUnreachable).toHaveBeenCalledTimes(1);

    const failing = firstValueFrom(service.getRun('run-1'));
    http.expectOne('/api/v1/agent-runs/run-1').flush({ message: 'boom' }, { status: 500, statusText: 'Server Error' });
    await expect(failing).rejects.toMatchObject({ status: 500 });
    // A 5xx is a live backend answering — still exactly one unreachable mark.
    expect(api.markUnreachable).toHaveBeenCalledTimes(1);
    http.verify();
  });

  it('formatDurationMs renders milliseconds human-readably', () => {
    expect(formatDurationMs(null)).toBe('—');
    expect(formatDurationMs(undefined)).toBe('—');
    expect(formatDurationMs(850)).toBe('850 ms');
    expect(formatDurationMs(12400)).toBe('12.4 s');
    expect(formatDurationMs(83000)).toBe('1m 23s');
  });
});

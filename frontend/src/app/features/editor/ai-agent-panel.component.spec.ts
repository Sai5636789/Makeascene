import { TestBed } from '@angular/core/testing';
import { describe, expect, it, vi } from 'vitest';
import { of, Subject } from 'rxjs';
import { AiAgentPanelComponent, SUGGESTED_AGENT_PROMPTS } from './ai-agent-panel.component';
import { AgentRun, AgentService, AgentToolCall } from '../../core/services/agent.service';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { AgentRealtimeEvent, RealtimeService } from '../../core/services/realtime.service';
import { newEmptyScene } from '../../core/models/scene';

const SCENE_ID = '00000000-0000-4000-8000-000000000001';

function baseRun(overrides: Partial<AgentRun> = {}): AgentRun {
  return {
    id: 'run-1',
    sceneId: SCENE_ID,
    projectId: 'project-1',
    status: 'QUEUED',
    prompt: 'Create a living room',
    summary: null,
    error: null,
    toolCallCount: 0,
    durationMs: null,
    createdAt: '2026-11-30T00:00:00Z',
    updatedAt: '2026-11-30T00:00:00Z',
    ...overrides,
  };
}

function toolCall(overrides: Partial<AgentToolCall> = {}): AgentToolCall {
  return {
    id: 'tool-1',
    toolName: 'create_room',
    arguments: { width: 6, depth: 5 },
    result: { objectIds: ['floor-1'] },
    status: 'OK',
    durationMs: 120,
    error: null,
    createdAt: '2026-11-30T00:00:01Z',
    ...overrides,
  };
}

function setup() {
  const agent = {
    startRun: vi.fn(() => of(baseRun())),
    getRun: vi.fn(() => of(baseRun({ status: 'RUNNING', toolCallCount: 1 }))),
    cancelRun: vi.fn(() => of(baseRun({ status: 'CANCELLED' }))),
    getRunTools: vi.fn(() => of([toolCall()])),
  };
  const sync = {
    reloadScene: vi.fn(() => Promise.resolve()),
    reloadSceneAndReseedHistory: vi.fn(() => Promise.resolve()),
    showToast: vi.fn(),
    getProjectId: vi.fn(() => 'project-1'),
  };
  const agentEvents = new Subject<AgentRealtimeEvent>();
  const realtime = {
    agentEvents$: agentEvents.asObservable(),
    isConnected: vi.fn(() => false),
    lastAgentEventAgeMs: vi.fn(() => Number.POSITIVE_INFINITY),
    noteRunStatus: vi.fn(),
    connect: vi.fn(),
    agentRunActive: () => false,
  };
  TestBed.configureTestingModule({
    imports: [AiAgentPanelComponent],
    providers: [
      { provide: AgentService, useValue: agent },
      { provide: SceneSyncService, useValue: sync },
      { provide: RealtimeService, useValue: realtime },
    ],
  });
  const state = TestBed.inject(SceneStateService);
  state.loadScene(newEmptyScene(SCENE_ID, 'Test Scene'));
  const fixture = TestBed.createComponent(AiAgentPanelComponent);
  fixture.detectChanges();
  return { fixture, agent, sync, realtime, agentEvents, state, component: fixture.componentInstance };
}

describe('AiAgentPanelComponent', () => {
  it('renders all five suggested prompts as clickable chips', () => {
    const { fixture } = setup();
    const el = fixture.nativeElement as HTMLElement;
    expect(SUGGESTED_AGENT_PROMPTS).toHaveLength(5);
    const chips = el.querySelectorAll('.chip');
    expect(chips.length).toBe(5);
    expect(chips[0].textContent).toContain('6×5 m living room');
    expect(chips[4].textContent).toContain('two floor lamps');
    fixture.destroy();
  });

  it('fills the prompt when a suggested chip is clicked', () => {
    const { fixture, component } = setup();
    const el = fixture.nativeElement as HTMLElement;
    (el.querySelectorAll('.chip')[1] as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(component.prompt()).toBe('Create an office with 4 desks, 4 chairs and a bookshelf');
    fixture.destroy();
  });

  it('sends a prompt, shows QUEUED, and disables Send while the run is active', () => {
    const { fixture, agent, component } = setup();
    component.prompt.set('Create a living room');
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    (el.querySelector('.send-btn') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(agent.startRun).toHaveBeenCalledWith(SCENE_ID, 'Create a living room');
    expect(el.textContent).toContain('QUEUED');
    expect((el.querySelector('.send-btn') as HTMLButtonElement).disabled).toBe(true);
    expect(el.querySelector('.cancel-btn')).not.toBeNull();
    fixture.destroy();
  });

  it('polls RUNNING → COMPLETED, shows the summary and tool count, and reloads the scene once', async () => {
    const { fixture, agent, sync, component } = setup();
    component.prompt.set('Create a living room');
    component.send();
    fixture.detectChanges();

    agent.getRun
      .mockReturnValueOnce(of(baseRun({ status: 'RUNNING', toolCallCount: 1 })))
      .mockReturnValueOnce(
        of(
          baseRun({
            status: 'COMPLETED',
            summary: 'Built a living room with a sofa, coffee table and TV.',
            toolCallCount: 2,
            durationMs: 12400,
          }),
        ),
      );
    agent.getRunTools.mockReturnValue(of([toolCall(), toolCall({ id: 'tool-2', toolName: 'add_object' })]));

    component.refreshRun();
    fixture.detectChanges();
    expect(fixture.nativeElement.textContent).toContain('RUNNING');

    component.refreshRun();
    fixture.detectChanges();
    await Promise.resolve();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('COMPLETED');
    expect(el.textContent).toContain('Built a living room with a sofa, coffee table and TV.');
    expect(el.textContent).toContain('2 tool calls');
    expect(el.textContent).toContain('12.4 s');
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);

    // A further terminal observation must not reload the scene again.
    component.refreshRun();
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('expands a tool record to show its arguments and result as JSON', () => {
    const { fixture, component } = setup();
    component.prompt.set('Create a living room');
    component.send();
    component.refreshRun();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('create_room');
    expect(el.textContent).toContain('OK');
    expect(el.textContent).not.toContain('"width": 6');
    (el.querySelector('.tool-head') as HTMLButtonElement).click();
    fixture.detectChanges();
    expect(el.textContent).toContain('"width": 6');
    expect(el.textContent).toContain('floor-1');
    fixture.destroy();
  });

  it('shows the Ollama-unavailable failure honestly, with the plain explanation', () => {
    const { fixture, agent, component } = setup();
    agent.getRun.mockReturnValue(
      of(
        baseRun({
          status: 'FAILED',
          error: 'Ollama is unavailable: connection refused at http://localhost:11434',
          durationMs: 850,
        }),
      ),
    );
    component.prompt.set('Create a living room');
    component.send();
    component.refreshRun();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    expect(el.textContent).toContain('FAILED');
    expect(el.textContent).toContain('Ollama is unavailable: connection refused at http://localhost:11434');
    expect(el.textContent).toContain("Ollama isn't running on this machine");
    expect(el.textContent).toContain('ollama serve');
    expect(el.textContent).toContain('qwen2.5:7b');
    expect(el.textContent).not.toContain('Agent is working');
    fixture.destroy();
  });

  it('cancel calls cancelRun, shows CANCELLED, and reloads the scene once', async () => {
    const { fixture, sync, component } = setup();
    component.prompt.set('Create a living room');
    component.send();
    fixture.detectChanges();
    const el = fixture.nativeElement as HTMLElement;
    (el.querySelector('.cancel-btn') as HTMLButtonElement).click();
    fixture.detectChanges();
    await Promise.resolve();
    expect(el.textContent).toContain('CANCELLED');
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);
    fixture.destroy();
  });

  it('does not send an empty prompt', () => {
    const { fixture, agent, component } = setup();
    component.prompt.set('   ');
    component.send();
    expect(agent.startRun).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('toasts "Scene updated by the agent." only for a COMPLETED run', async () => {
    const { fixture, agent, sync, component } = setup();
    agent.getRun.mockReturnValue(
      of(
        baseRun({
          status: 'COMPLETED',
          summary: 'Built a living room.',
          toolCallCount: 2,
          durationMs: 12400,
        }),
      ),
    );
    component.prompt.set('Create a living room');
    component.send();
    component.refreshRun();
    await Promise.resolve();
    await Promise.resolve();
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);
    expect(sync.showToast).toHaveBeenCalledWith('Scene updated by the agent.');
    fixture.destroy();
  });

  it('does NOT toast "Scene updated by the agent." for a FAILED run with 0 tool calls', async () => {
    const { fixture, agent, sync, component } = setup();
    agent.getRun.mockReturnValue(
      of(
        baseRun({
          status: 'FAILED',
          error: 'Ollama is unavailable: connection refused at http://localhost:11434',
          toolCallCount: 0,
          durationMs: 850,
        }),
      ),
    );
    agent.getRunTools.mockReturnValue(of([]));
    component.prompt.set('Create a living room');
    component.send();
    component.refreshRun();
    await Promise.resolve();
    await Promise.resolve();
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);
    expect(sync.showToast).not.toHaveBeenCalledWith('Scene updated by the agent.');
    expect(sync.showToast).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('updates the run live from a socket AGENT_COMPLETED event and confirms it with one REST fetch', async () => {
    const { fixture, agent, sync, agentEvents, component } = setup();
    agent.getRun.mockReturnValue(
      of(
        baseRun({
          status: 'COMPLETED',
          summary: 'Built a living room.',
          toolCallCount: 1,
          durationMs: 5000,
        }),
      ),
    );
    component.prompt.set('Create a living room');
    component.send();
    fixture.detectChanges();
    agentEvents.next({
      eventType: 'AGENT_COMPLETED',
      runId: 'run-1',
      sceneId: SCENE_ID,
      status: 'COMPLETED',
      toolCallCount: 1,
      durationMs: 5000,
      summary: 'Built a living room.',
    });
    await Promise.resolve();
    await Promise.resolve();
    expect(agent.getRun).toHaveBeenCalledWith('run-1');
    expect(component.run()?.status).toBe('COMPLETED');
    expect(sync.reloadSceneAndReseedHistory).toHaveBeenCalledTimes(1);
    expect(sync.showToast).toHaveBeenCalledWith('Scene updated by the agent.');
    fixture.destroy();
  });

  it('merges a TOOL_COMPLETED event into the tool list without a REST poll', () => {
    const { fixture, agent, agentEvents, component } = setup();
    component.prompt.set('Create a living room');
    component.send();
    agentEvents.next({
      eventType: 'TOOL_COMPLETED',
      runId: 'run-1',
      sceneId: SCENE_ID,
      toolName: 'create_room',
      toolCallId: 'tool-9',
      toolStatus: 'OK',
      durationMs: 120,
      toolCallCount: 1,
    });
    expect(component.tools()).toHaveLength(1);
    expect(component.tools()[0].toolName).toBe('create_room');
    expect(component.tools()[0].status).toBe('OK');
    expect(agent.getRun).not.toHaveBeenCalled();
    fixture.destroy();
  });

  it('skips a poll tick while the socket is live and delivering, and polls again when it goes quiet', () => {
    const { fixture, agent, realtime, component } = setup();
    component.prompt.set('Create a living room');
    component.send();
    (realtime.isConnected as unknown as { mockReturnValue: (v: boolean) => void }).mockReturnValue(true);
    (realtime.lastAgentEventAgeMs as unknown as { mockReturnValue: (v: number) => void }).mockReturnValue(100);
    component.refreshRun();
    expect(agent.getRun).not.toHaveBeenCalled();
    (realtime.lastAgentEventAgeMs as unknown as { mockReturnValue: (v: number) => void }).mockReturnValue(20_000);
    component.refreshRun();
    expect(agent.getRun).toHaveBeenCalledWith('run-1');
    fixture.destroy();
  });
});

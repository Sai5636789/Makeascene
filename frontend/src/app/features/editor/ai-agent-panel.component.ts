import { JsonPipe } from '@angular/common';
import { Component, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { forkJoin, Subscription } from 'rxjs';
import {
  AgentRun,
  AgentService,
  AgentToolCall,
  formatDurationMs,
  isAgentRunTerminal,
  isOllamaUnavailableError,
} from '../../core/services/agent.service';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { AgentRealtimeEvent, RealtimeService } from '../../core/services/realtime.service';

/** Suggested prompts shown as clickable chips — the verification prompts. */
export const SUGGESTED_AGENT_PROMPTS: readonly string[] = [
  'Create a 6×5 m living room with a sofa, coffee table, TV, two plants and warm lighting',
  'Create an office with 4 desks, 4 chairs and a bookshelf',
  'Move the sofa closer to the TV and make it dark blue',
  'Find the overlapping furniture and correct the layout',
  'Add two floor lamps near the sofa',
];

const POLL_INTERVAL_MS = 2000;

/**
 * AI agent panel: type a prompt (or tap a suggested one), send it, and
 * watch the run live — status, tool calls, summary, and errors exactly
 * as the backend reports them.
 *
 * Polling: GET run + GET tools every ~2 s while the run is active,
 * stopping at a terminal status. When the run reaches a terminal state
 * the authoritative scene is reloaded once so the viewport shows what
 * the agent built.
 *
 * Live updates: when the realtime socket is connected, AGENT_* and TOOL_*
 * events update the panel as they arrive and the poll ticks are skipped
 * while the socket keeps delivering (an event for this run within the
 * last 10 s). If the socket drops or goes quiet, the next poll tick
 * runs the REST refresh instead — polling is the status-recovery
 * fallback, not a second live channel. A terminal state seen over the
 * socket is confirmed with one REST fetch (authoritative summary,
 * error, duration, and full tool records) before the scene reloads.
 *
 * Honest degraded state: with Ollama down the run goes
 * QUEUED → RUNNING → FAILED and the panel shows the backend's
 * "Ollama is unavailable" error verbatim, with a plain explanation of
 * how to start Ollama — never a fake "working" status or fake tool
 * records.
 */
@Component({
  selector: 'app-ai-agent-panel',
  imports: [FormsModule, JsonPipe],
  template: `
    <div class="agent">
      <h3>AI Agent</h3>
      <p class="intro">Describe the scene in plain language and the agent builds it, tool call by tool call.</p>

      <div class="suggestions" aria-label="Suggested prompts">
        @for (suggestion of suggestions; track suggestion) {
          <button type="button" class="chip" (click)="useSuggested(suggestion)"
            [disabled]="isActive() || sending()">
            {{ suggestion }}
          </button>
        }
      </div>

      <label class="prompt-label" for="agent-prompt">Prompt</label>
      <textarea id="agent-prompt" rows="3" [ngModel]="prompt()" (ngModelChange)="prompt.set($event)" [disabled]="isActive() || sending()"
        placeholder="Describe the scene you want…" aria-label="Agent prompt"></textarea>

      <div class="actions">
        <button type="button" class="send-btn" (click)="send()"
          [disabled]="isActive() || sending() || !prompt().trim() || !sceneId()">
          {{ sending() ? 'Starting…' : 'Send' }}
        </button>
        @if (isActive()) {
          <button type="button" class="cancel-btn" (click)="cancel()">Cancel run</button>
        }
      </div>
      @if (!sceneId()) {
        <p class="error" role="alert">No scene loaded — open a scene to use the agent.</p>
      }
      @if (sendError()) {
        <p class="error" role="alert">{{ sendError() }}</p>
      }

      @if (run(); as current) {
        <div class="run" role="status">
          <p class="status-line">
            <span class="badge" [class.active]="isActive()" [class.done]="current.status === 'COMPLETED'"
              [class.partial]="current.status === 'PARTIALLY_COMPLETED'"
              [class.failed]="current.status === 'FAILED' || current.status === 'CANCELLED'">
              {{ current.status }}
            </span>
            @if (isActive()) {
              <span class="spinner" aria-hidden="true"></span>
              <span>Agent is working…</span>
            }
            <span class="meta">{{ current.toolCallCount }} tool call{{ current.toolCallCount === 1 ? '' : 's' }}</span>
            <span class="meta">{{ formatDuration(current.durationMs) }}</span>
            @if (isActive()) {
              <span class="meta">{{ realtime.isConnected() ? 'live updates' : 'polling for updates' }}</span>
            }
            @if (activeToolName()) {
              <span class="meta">Running: {{ activeToolName() }}</span>
            }
          </p>
          <p class="run-prompt">“{{ current.prompt }}”</p>

          @if (current.summary) {
            <p class="summary">{{ current.summary }}</p>
          }

          @if (current.error) {
            <div class="error-box" role="alert">
              <p class="error-text">{{ current.error }}</p>
              @if (isOllamaError(current)) {
                <p class="error-help">Ollama isn't running on this machine — start it with
                  <code>ollama serve</code> and pull <code>qwen2.5:7b</code>, then retry.</p>
              }
            </div>
          }

          @if (pollError()) {
            <p class="error" role="alert">{{ pollError() }}</p>
          }

          @if (tools().length > 0) {
            <p class="section">Tool calls ({{ tools().length }})</p>
            <ul class="tools">
              @for (tool of tools(); track tool.id) {
                <li class="tool">
                  <button type="button" class="tool-head" (click)="toggleTool(tool.id)"
                    [attr.aria-expanded]="isExpanded(tool.id)">
                    <span class="tool-name">{{ tool.toolName }}</span>
                    <span class="tool-status" [class.ok]="tool.status === 'OK'" [class.err]="tool.status === 'ERROR'">
                      {{ tool.status }}
                    </span>
                    <span class="tool-duration">{{ formatDuration(tool.durationMs) }}</span>
                    <span class="tool-chevron" aria-hidden="true">{{ isExpanded(tool.id) ? '▾' : '▸' }}</span>
                  </button>
                  @if (isExpanded(tool.id)) {
                    <div class="tool-body">
                      <p class="tool-label">Arguments</p>
                      <pre>{{ tool.arguments | json }}</pre>
                      <p class="tool-label">Result</p>
                      <pre>{{ tool.result | json }}</pre>
                      @if (tool.error) {
                        <p class="error-text">{{ tool.error }}</p>
                      }
                    </div>
                  }
                </li>
              }
            </ul>
          } @else if (isActive()) {
            <p class="muted">No tool calls yet — the agent hasn't called a tool.</p>
          }
        </div>
      } @else {
        <p class="muted">No agent run yet. Send a prompt to start one.</p>
      }
    </div>
  `,
  styles: [`
    .agent { padding: 12px; display: flex; flex-direction: column; gap: 10px; height: 100%; font-size: 12px; }
    h3 { font-size: 13px; margin: 0; }
    .intro { margin: 0; color: var(--sm-text-muted); line-height: 1.4; }
    .suggestions { display: flex; flex-wrap: wrap; gap: 6px; }
    .chip { padding: 5px 9px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 999px; color: var(--sm-text); cursor: pointer; font-size: 11px; }
    .chip:hover:not(:disabled) { border-color: var(--sm-accent); }
    .chip:disabled { opacity: 0.45; cursor: not-allowed; }
    .prompt-label { font-size: 11px; font-weight: 600; text-transform: uppercase; color: var(--sm-text-muted); }
    textarea { width: 100%; box-sizing: border-box; padding: 8px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); font: inherit; resize: vertical; }
    textarea:disabled { opacity: 0.55; }
    .actions { display: flex; gap: 8px; }
    .send-btn { padding: 7px 14px; background: var(--sm-accent); border: 1px solid var(--sm-accent); border-radius: 5px; color: #fff; cursor: pointer; font-size: 12px; }
    .send-btn:hover:not(:disabled) { background: var(--sm-accent-hover); }
    .send-btn:disabled { opacity: 0.45; cursor: not-allowed; }
    .cancel-btn { padding: 7px 12px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; }
    .cancel-btn:hover { border-color: var(--sm-danger); color: #f0a49c; }
    .error { color: var(--sm-danger); margin: 0; line-height: 1.4; }
    .muted { color: var(--sm-text-faint); margin: 0; line-height: 1.4; }
    .run { border-top: 1px solid var(--sm-border); padding-top: 10px; display: flex; flex-direction: column; gap: 8px; }
    .status-line { display: flex; align-items: center; gap: 8px; margin: 0; flex-wrap: wrap; }
    .badge { font-size: 11px; font-weight: 700; padding: 2px 7px; border-radius: 3px; background: var(--sm-surface-3); color: var(--sm-text-muted); }
    .badge.active { background: rgba(74, 144, 217, 0.2); color: #bcd8f5; }
    .badge.done { background: rgba(92, 184, 122, 0.2); color: var(--sm-ok); }
    .badge.partial { background: rgba(217, 164, 65, 0.2); color: var(--sm-warn); }
    .badge.failed { background: rgba(217, 106, 95, 0.2); color: var(--sm-danger); }
    .spinner { width: 12px; height: 12px; border: 2px solid var(--sm-border-strong); border-top-color: var(--sm-accent); border-radius: 50%; animation: spin 0.8s linear infinite; }
    @keyframes spin { to { transform: rotate(360deg); } }
    .meta { color: var(--sm-text-muted); font-family: var(--sm-mono); font-size: 11px; }
    .run-prompt { margin: 0; color: var(--sm-text-muted); font-style: italic; line-height: 1.4; }
    .summary { margin: 0; line-height: 1.5; }
    .error-box { background: rgba(217, 106, 95, 0.12); border: 1px solid rgba(217, 106, 95, 0.4); border-radius: 5px; padding: 8px; }
    .error-box .error-text { color: #f0a49c; margin: 0 0 6px; line-height: 1.4; }
    .error-box .error-help { color: var(--sm-text-muted); margin: 0; line-height: 1.4; }
    .error-box code { font-family: var(--sm-mono); font-size: 11px; background: var(--sm-surface-3); padding: 1px 4px; border-radius: 3px; }
    .section { font-size: 11px; font-weight: 600; text-transform: uppercase; color: var(--sm-text-muted); margin: 0; }
    .tools { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
    .tool { background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; overflow: hidden; }
    .tool-head { width: 100%; display: flex; align-items: center; gap: 8px; padding: 7px 8px; background: none; border: none; color: var(--sm-text); cursor: pointer; font-size: 12px; text-align: left; }
    .tool-name { font-family: var(--sm-mono); }
    .tool-status { font-size: 10px; font-weight: 700; padding: 1px 6px; border-radius: 3px; }
    .tool-status.ok { background: rgba(92, 184, 122, 0.2); color: var(--sm-ok); }
    .tool-status.err { background: rgba(217, 106, 95, 0.2); color: var(--sm-danger); }
    .tool-duration { margin-left: auto; color: var(--sm-text-muted); font-family: var(--sm-mono); font-size: 11px; }
    .tool-body { border-top: 1px solid var(--sm-border); padding: 8px; display: flex; flex-direction: column; gap: 4px; }
    .tool-label { margin: 0; font-size: 11px; font-weight: 600; color: var(--sm-text-muted); }
    .tool-body pre { margin: 0; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; padding: 6px; font-family: var(--sm-mono); font-size: 11px; white-space: pre-wrap; max-height: 180px; overflow-y: auto; }
    .tool-body .error-text { color: var(--sm-danger); margin: 0; line-height: 1.4; }
  `],
})
export class AiAgentPanelComponent implements OnDestroy {
  private readonly agent = inject(AgentService);
  private readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  readonly realtime = inject(RealtimeService);

  readonly suggestions = SUGGESTED_AGENT_PROMPTS;
  readonly prompt = signal('');
  readonly run = signal<AgentRun | null>(null);
  readonly tools = signal<AgentToolCall[]>([]);
  readonly sending = signal(false);
  readonly sendError = signal<string | null>(null);
  readonly pollError = signal<string | null>(null);
  /** Tool currently executing, from a TOOL_STARTED event (cleared on completion). */
  readonly activeToolName = signal<string | null>(null);
  private readonly expandedIds = signal<ReadonlySet<string>>(new Set());
  private pollTimer: ReturnType<typeof setInterval> | null = null;
  /** Run id whose terminal state already triggered the one scene reload. */
  private sceneRefreshedFor: string | null = null;
  private readonly agentEventsSub: Subscription;

  constructor() {
    // Live agent events arrive here whenever the socket is up; the
    // handler ignores events for other scenes/runs. Polling (below)
    // stays armed as the fallback and skips ticks while events flow.
    this.agentEventsSub = this.realtime.agentEvents$.subscribe((event) =>
      this.onAgentEvent(event),
    );
  }

  /** Scene the run targets (the scene currently open in the editor). */
  sceneId(): string | null {
    return this.state.scene()?.sceneId ?? null;
  }

  isActive(): boolean {
    const current = this.run();
    return !!current && !isAgentRunTerminal(current.status);
  }

  isOllamaError(current: AgentRun): boolean {
    return isOllamaUnavailableError(current.error);
  }

  isExpanded(toolId: string): boolean {
    return this.expandedIds().has(toolId);
  }

  toggleTool(toolId: string): void {
    this.expandedIds.update((ids) => {
      const next = new Set(ids);
      if (next.has(toolId)) next.delete(toolId);
      else next.add(toolId);
      return next;
    });
  }

  formatDuration(durationMs: number | null | undefined): string {
    return formatDurationMs(durationMs);
  }

  useSuggested(suggestion: string): void {
    if (this.isActive() || this.sending()) return;
    this.prompt.set(suggestion);
  }

  send(): void {
    const sceneId = this.sceneId();
    const text = this.prompt().trim();
    if (!sceneId || !text || this.isActive() || this.sending()) return;
    this.sending.set(true);
    this.sendError.set(null);
    this.pollError.set(null);
    this.agent.startRun(sceneId, text).subscribe({
      next: (started) => {
        this.sending.set(false);
        this.run.set(started);
        this.tools.set([]);
        this.expandedIds.set(new Set());
        this.activeToolName.set(null);
        this.sceneRefreshedFor = null;
        this.realtime.noteRunStatus(started);
        // The editor normally owns the socket; connect defensively if it
        // is down so live events still reach this run.
        if (!isAgentRunTerminal(started.status) && !this.realtime.isConnected()) {
          const projectId = this.sync.getProjectId();
          if (projectId) this.realtime.connect(projectId, sceneId);
        }
        if (isAgentRunTerminal(started.status)) {
          this.onTerminal(started);
        } else {
          this.startPolling();
        }
      },
      error: (err: unknown) => {
        this.sending.set(false);
        this.sendError.set(this.describeStartError(err));
      },
    });
  }

  cancel(): void {
    const current = this.run();
    if (!current || !this.isActive()) return;
    this.stopPolling();
    this.agent.cancelRun(current.id).subscribe({
      next: (cancelled) => {
        this.run.set(cancelled);
        this.activeToolName.set(null);
        this.onTerminal(cancelled);
      },
      error: (err: unknown) => {
        this.sendError.set(this.describeStartError(err));
        // The cancel failed — resume polling so the run's real state still shows.
        if (this.run() && this.isActive()) this.startPolling();
      },
    });
  }

  ngOnDestroy(): void {
    this.stopPolling();
    this.agentEventsSub.unsubscribe();
  }

  /**
   * Live agent event from the socket. Events for another scene or run
   * only update the active-run lock; events for the current run update
   * the panel immediately. A terminal event is confirmed with one REST
   * fetch so the summary, error, duration, and full tool records are
   * authoritative before the scene reloads.
   */
  onAgentEvent(event: AgentRealtimeEvent): void {
    const current = this.run();
    if (event.sceneId && event.sceneId !== this.sceneId()) return;
    if (!current || event.runId !== current.id) {
      if (event.status && !isAgentRunTerminal(event.status)) {
        this.realtime.noteRunStatus({ id: event.runId, status: event.status } as AgentRun);
      }
      return;
    }
    switch (event.eventType) {
      case 'TOOL_STARTED':
        if (event.toolName) this.activeToolName.set(event.toolName);
        break;
      case 'TOOL_COMPLETED':
      case 'TOOL_FAILED':
        if (event.toolName && this.activeToolName() === event.toolName) {
          this.activeToolName.set(null);
        }
        this.upsertLiveTool(event);
        break;
      case 'AGENT_STARTED':
      case 'AGENT_COMPLETED':
      case 'AGENT_FAILED':
      case 'AGENT_CANCELLED': {
        this.activeToolName.set(null);
        const status = event.status ?? current.status;
        const merged: AgentRun = {
          ...current,
          status,
          toolCallCount: event.toolCallCount ?? current.toolCallCount,
          durationMs: event.durationMs ?? current.durationMs,
          summary: event.summary ?? current.summary,
          error: event.error ?? current.error,
        };
        this.run.set(merged);
        this.realtime.noteRunStatus(merged);
        if (isAgentRunTerminal(status)) {
          this.stopPolling();
          this.fetchFinalState(current.id);
        }
        break;
      }
    }
  }

  /**
   * Merge a finished tool call from a TOOL_COMPLETED/FAILED event into
   * the tool list. The event carries the final status and duration; any
   * field it omits stays as the REST fetch on terminal will fill it in.
   */
  private upsertLiveTool(event: AgentRealtimeEvent): void {
    if (!event.toolCallId || !event.toolName || !event.toolStatus) return;
    const record: AgentToolCall = {
      id: event.toolCallId,
      toolName: event.toolName,
      arguments: event.arguments ?? {},
      result: event.result ?? null,
      status: event.toolStatus,
      durationMs: event.durationMs ?? null,
      error: event.error ?? null,
      createdAt: new Date().toISOString(),
    };
    this.tools.update((tools) => {
      const index = tools.findIndex((t) => t.id === record.id);
      if (index === -1) return [...tools, record];
      const next = [...tools];
      next[index] = record;
      return next;
    });
    const current = this.run();
    if (current && event.toolCallCount !== undefined && event.toolCallCount > current.toolCallCount) {
      this.run.set({ ...current, toolCallCount: event.toolCallCount });
    }
  }

  /**
   * One authoritative REST refresh (run + tools) after a terminal event
   * seen over the socket. Falls back to the merged run if the fetch
   * fails, so the terminal state still reloads the scene.
   */
  private fetchFinalState(runId: string): void {
    forkJoin({
      run: this.agent.getRun(runId),
      tools: this.agent.getRunTools(runId),
    }).subscribe({
      next: ({ run, tools }) => {
        this.run.set(run);
        this.tools.set(tools);
        this.pollError.set(null);
        this.onTerminal(run);
      },
      error: () => {
        const current = this.run();
        if (current) this.onTerminal(current);
      },
    });
  }

  /**
   * One poll tick: refresh the run and its tool calls together. Exposed
   * (not private) so tests can drive a tick deterministically without
   * waiting on the 2 s timer. Skipped while the socket is connected and
   * has delivered an event for this run within the last 10 s — the
   * socket is the live channel then, and polling is only the fallback
   * that resumes when the socket drops or goes quiet.
   */
  refreshRun(): void {
    const current = this.run();
    if (!current || isAgentRunTerminal(current.status)) return;
    if (this.realtime.isConnected() && this.realtime.lastAgentEventAgeMs(current.id) < 10_000) {
      return;
    }
    forkJoin({
      run: this.agent.getRun(current.id),
      tools: this.agent.getRunTools(current.id),
    }).subscribe({
      next: ({ run, tools }) => {
        this.run.set(run);
        this.tools.set(tools);
        this.pollError.set(null);
        this.realtime.noteRunStatus(run);
        if (isAgentRunTerminal(run.status)) {
          this.stopPolling();
          this.onTerminal(run);
        }
      },
      error: (err: unknown) => {
        this.pollError.set(
          err instanceof HttpErrorResponse && err.status === 0
            ? 'Lost connection to the backend while polling — retrying.'
            : 'Could not refresh the run status — retrying.',
        );
      },
    });
  }

  private startPolling(): void {
    this.stopPolling();
    this.pollTimer = setInterval(() => this.refreshRun(), POLL_INTERVAL_MS);
  }

  private stopPolling(): void {
    if (this.pollTimer !== null) {
      clearInterval(this.pollTimer);
      this.pollTimer = null;
    }
  }

  /**
   * Terminal state reached: stop polling and reload the authoritative
   * scene once so the viewport shows what the agent built. Guarded by
   * run id so a second terminal observation (e.g. a late poll) never
   * reloads twice for the same run. The "Scene updated by the agent."
   * toast is only for runs that actually changed the scene (COMPLETED /
   * PARTIALLY_COMPLETED) — a FAILED or CANCELLED run with no tool calls
   * changed nothing and must not claim it did.
   */
  private onTerminal(run: AgentRun): void {
    this.stopPolling();
    this.activeToolName.set(null);
    this.realtime.noteRunStatus(run);
    if (this.sceneRefreshedFor === run.id) return;
    this.sceneRefreshedFor = run.id;
    void this.sync
      .reloadSceneAndReseedHistory()
      .then(() => {
        if (run.status === 'COMPLETED' || run.status === 'PARTIALLY_COMPLETED') {
          this.sync.showToast('Scene updated by the agent.');
        }
      })
      .catch(() => this.sync.showToast('Agent run finished, but the scene could not be reloaded.', 'error'));
  }

  private describeStartError(err: unknown): string {
    if (err instanceof HttpErrorResponse) {
      if (err.status === 0) return 'Could not start the agent run — cannot reach the backend at localhost:8080.';
      if (err.status === 409) {
        const message = (err.error as { message?: string } | null)?.message;
        return message ? `Could not start the agent run — ${message}` : 'Could not start the agent run — the server rejected the request.';
      }
      const message = (err.error as { message?: string } | null)?.message;
      return message ? `Could not start the agent run — ${message}` : 'Could not start the agent run — the server returned an error.';
    }
    return 'Could not start the agent run.';
  }
}

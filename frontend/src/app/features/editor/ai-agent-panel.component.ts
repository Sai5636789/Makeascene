import { JsonPipe } from '@angular/common';
import { Component, inject, OnDestroy, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { HttpErrorResponse } from '@angular/common/http';
import { forkJoin } from 'rxjs';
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
    .chip { padding: 5px 9px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 999px; color: var(--sm-text); cursor: pointer; font-size: 11px; text-align: left; line-height: 1.35; }
    .chip:hover:not(:disabled) { border-color: var(--sm-accent); }
    .chip:disabled { opacity: 0.45; cursor: not-allowed; }
    .prompt-label { font-size: 11px; font-weight: 600; letter-spacing: 0.06em; text-transform: uppercase; color: var(--sm-text-muted); }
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
    .badge { font-size: 11px; font-weight: 700; letter-spacing: 0.05em; padding: 2px 7px; border-radius: 3px; background: var(--sm-surface-3); color: var(--sm-text-muted); }
    .badge.active { background: rgba(74, 144, 217, 0.2); color: #bcd8f5; }
    .badge.done { background: rgba(92, 184, 122, 0.2); color: var(--sm-ok); }
    .badge.partial { background: rgba(217, 164, 65, 0.2); color: var(--sm-warn); }
    .badge.failed { background: rgba(217, 106, 95, 0.2); color: var(--sm-danger); }
    .spinner { width: 12px; height: 12px; border: 2px solid var(--sm-border-strong); border-top-color: var(--sm-accent); border-radius: 50%; animation: spin 0.8s linear infinite; flex-shrink: 0; }
    @keyframes spin { to { transform: rotate(360deg); } }
    .meta { color: var(--sm-text-muted); font-family: var(--sm-mono); font-size: 11px; }
    .run-prompt { margin: 0; color: var(--sm-text-muted); font-style: italic; line-height: 1.4; }
    .summary { margin: 0; line-height: 1.5; }
    .error-box { background: rgba(217, 106, 95, 0.12); border: 1px solid rgba(217, 106, 95, 0.4); border-radius: 5px; padding: 8px; }
    .error-box .error-text { color: #f0a49c; margin: 0 0 6px; line-height: 1.4; }
    .error-box .error-help { color: var(--sm-text-muted); margin: 0; line-height: 1.4; }
    .error-box code { font-family: var(--sm-mono); font-size: 11px; background: var(--sm-surface-3); padding: 1px 4px; border-radius: 3px; }
    .section { font-size: 11px; font-weight: 600; letter-spacing: 0.06em; text-transform: uppercase; color: var(--sm-text-muted); margin: 0; }
    .tools { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
    .tool { background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; overflow: hidden; }
    .tool-head { width: 100%; display: flex; align-items: center; gap: 8px; padding: 7px 8px; background: none; border: none; color: var(--sm-text); cursor: pointer; font-size: 12px; text-align: left; }
    .tool-name { font-family: var(--sm-mono); }
    .tool-status { font-size: 10px; font-weight: 700; padding: 1px 6px; border-radius: 3px; }
    .tool-status.ok { background: rgba(92, 184, 122, 0.2); color: var(--sm-ok); }
    .tool-status.err { background: rgba(217, 106, 95, 0.2); color: var(--sm-danger); }
    .tool-duration { margin-left: auto; color: var(--sm-text-muted); font-family: var(--sm-mono); font-size: 11px; white-space: nowrap; }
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

  readonly suggestions = SUGGESTED_AGENT_PROMPTS;
  readonly prompt = signal('');
  readonly run = signal<AgentRun | null>(null);
  readonly tools = signal<AgentToolCall[]>([]);
  readonly sending = signal(false);
  readonly sendError = signal<string | null>(null);
  readonly pollError = signal<string | null>(null);
  private readonly expandedIds = signal<ReadonlySet<string>>(new Set());
  private pollTimer: ReturnType<typeof setInterval> | null = null;
  /** Run id whose terminal state already triggered the one scene reload. */
  private sceneRefreshedFor: string | null = null;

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
        this.sceneRefreshedFor = null;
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
  }

  /**
   * One poll tick: refresh the run and its tool calls together. Exposed
   * (not private) so tests can drive a tick deterministically without
   * waiting on the 2 s timer.
   */
  refreshRun(): void {
    const current = this.run();
    if (!current || isAgentRunTerminal(current.status)) return;
    forkJoin({
      run: this.agent.getRun(current.id),
      tools: this.agent.getRunTools(current.id),
    }).subscribe({
      next: ({ run, tools }) => {
        this.run.set(run);
        this.tools.set(tools);
        this.pollError.set(null);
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
   * reloads twice for the same run.
   */
  private onTerminal(run: AgentRun): void {
    this.stopPolling();
    if (this.sceneRefreshedFor === run.id) return;
    this.sceneRefreshedFor = run.id;
    void this.sync
      .reloadScene()
      .then(() => this.sync.showToast('Scene updated by the agent.'))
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

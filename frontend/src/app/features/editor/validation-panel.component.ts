import { Component, computed, inject, signal } from '@angular/core';
import { HttpErrorResponse } from '@angular/common/http';
import { SceneStateService } from '../../core/services/scene-state.service';
import { SceneSyncService } from '../../core/services/scene-sync.service';
import { RealtimeService } from '../../core/services/realtime.service';
import {
  ServerValidationResult,
  ValidationIssueDto,
} from '../../core/services/api.service';
import { validateScene } from '../../core/services/validation.service';

type ServerState = 'idle' | 'loading' | 'done' | 'error';

/**
 * Validation tab: live client-side checks (as before) plus server-side
 * validation via POST .../validate. The server result shows its status
 * (VALID / WARNING / INVALID), each issue with its message and suggested
 * correction, and a "Move to suggested position" action where the backend
 * returns a placement for that object.
 */
@Component({
  selector: 'app-validation-panel',
  template: `
    <div class="validation">
      <button type="button" class="run-btn" (click)="runServerValidation()"
        [disabled]="serverState() === 'loading' || !state.scene()">
        {{ serverState() === 'loading' ? 'Validating…' : 'Run server validation' }}
      </button>

      @if (serverState() === 'loading') {
        <p class="loading" role="status">Checking the scene on the server…</p>
      } @else if (serverState() === 'error') {
        <p class="error" role="alert">{{ serverError() }}</p>
      } @else if (serverResult(); as result) {
        <p class="status-line" role="status">
          <span class="badge" [class.valid]="result.status === 'VALID'"
            [class.warning]="result.status === 'WARNING'" [class.invalid]="result.status === 'INVALID'">
            {{ result.status }}
          </span>
          @if (result.issues.length === 0) {
            Server validation passed — no issues found.
          } @else {
            {{ result.issues.length }} server issue{{ result.issues.length === 1 ? '' : 's' }} found
          }
        </p>
        <ul>
          @for (issue of result.issues; track $index) {
            <li class="issue">
              <span class="warn-dot" aria-hidden="true">!</span>
              <span class="issue-body">
                <span class="issue-msg">{{ issue.message }}</span>
                @if (issue.suggestedCorrection || issue.suggestion) {
                  <span class="issue-fix">Suggested fix: {{ issue.suggestedCorrection ?? issue.suggestion }}</span>
                }
                @if (suggestionFor(issue); as suggestion) {
                  <button type="button" class="suggest-btn" (click)="applySuggestion(suggestion)"
                    [disabled]="applyingId() === suggestion.objectId || locked()"
                    [title]="locked() ? 'Paused while an agent run is active' : 'Move to suggested position'">
                    {{ applyingId() === suggestion.objectId ? 'Moving…' : 'Move to suggested position' }}
                  </button>
                }
              </span>
            </li>
          }
        </ul>
      }

      <div class="local">
        <p class="section">Live checks</p>
        @if (issues().length === 0) {
          <p class="clean">✓ No live issues — empty scene, zero-scale, duplicate names, below-ground checks pass.</p>
        } @else {
          <p class="summary" role="status">{{ issues().length }} live issue{{ issues().length === 1 ? '' : 's' }} found</p>
          <ul>
            @for (issue of issues(); track $index) {
              <li class="issue" [class.clickable]="!!issue.objectId" (click)="selectIssue(issue.objectId)">
                <span class="warn-dot" aria-hidden="true">!</span>
                {{ issue.message }}
              </li>
            }
          </ul>
        }
      </div>
    </div>
  `,
  styles: [`
    .validation { padding: 12px; font-size: 12px; }
    .run-btn { padding: 6px 10px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; color: var(--sm-text); cursor: pointer; font-size: 12px; margin-bottom: 10px; }
    .run-btn:hover:not(:disabled) { border-color: var(--sm-accent); }
    .run-btn:disabled { opacity: 0.45; cursor: not-allowed; }
    .loading { color: var(--sm-text-muted); margin: 0 0 10px; }
    .error { color: var(--sm-danger); margin: 0 0 10px; line-height: 1.4; }
    .status-line { display: flex; align-items: center; gap: 8px; margin: 0 0 8px; line-height: 1.4; }
    .badge { font-size: 11px; font-weight: 700; letter-spacing: 0.05em; padding: 2px 7px; border-radius: 3px; }
    .badge.valid { background: rgba(92, 184, 122, 0.2); color: var(--sm-ok); }
    .badge.warning { background: rgba(217, 164, 65, 0.2); color: var(--sm-warn); }
    .badge.invalid { background: rgba(217, 106, 95, 0.2); color: var(--sm-danger); }
    .clean { color: var(--sm-ok); margin: 0 0 8px; }
    .summary { color: var(--sm-warn); font-weight: 600; margin: 0 0 8px; }
    ul { list-style: none; margin: 0 0 10px; padding: 0; display: flex; flex-direction: column; gap: 6px; }
    .issue { display: flex; gap: 8px; align-items: flex-start; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; padding: 8px; line-height: 1.4; }
    .issue.clickable { cursor: pointer; }
    .issue.clickable:hover { border-color: var(--sm-warn); }
    .issue-body { display: flex; flex-direction: column; gap: 4px; min-width: 0; }
    .issue-msg { overflow-wrap: anywhere; }
    .issue-fix { color: var(--sm-text-muted); font-size: 11px; }
    .suggest-btn { align-self: flex-start; padding: 4px 8px; background: var(--sm-surface-2); border: 1px solid var(--sm-accent); border-radius: 4px; color: #bcd8f5; cursor: pointer; font-size: 11px; }
    .suggest-btn:hover:not(:disabled) { background: rgba(74, 144, 217, 0.25); }
    .suggest-btn:disabled { opacity: 0.5; cursor: wait; }
    .warn-dot { flex-shrink: 0; width: 16px; height: 16px; border-radius: 50%; background: var(--sm-warn); color: #14161a; font-size: 11px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; margin-top: 1px; }
    .local { border-top: 1px solid var(--sm-border); padding-top: 10px; }
    .section { font-size: 11px; font-weight: 600; letter-spacing: 0.06em; text-transform: uppercase; color: var(--sm-text-muted); margin: 0 0 8px; }
  `],
})
export class ValidationPanelComponent {
  private readonly state = inject(SceneStateService);
  private readonly sync = inject(SceneSyncService);
  private readonly realtime = inject(RealtimeService);

  readonly issues = computed(() => validateScene(this.state.scene()));
  readonly serverState = signal<ServerState>('idle');
  readonly serverResult = signal<ServerValidationResult | null>(null);
  readonly serverError = signal<string | null>(null);
  readonly applyingId = signal<string | null>(null);

  /** True while an agent run is active — applying a fix is a mutation, so it is disabled. */
  locked(): boolean {
    return this.realtime.agentRunActive();
  }

  selectIssue(objectId?: string): void {
    if (objectId) this.state.select(objectId);
  }

  async runServerValidation(): Promise<void> {
    if (this.serverState() === 'loading' || !this.state.scene()) return;
    this.serverState.set('loading');
    this.serverError.set(null);
    try {
      const result = await this.sync.validate();
      this.serverResult.set(result);
      this.serverState.set('done');
    } catch (err) {
      this.serverState.set('error');
      this.serverError.set(
        err instanceof HttpErrorResponse && err.status === 0
          ? 'Server validation failed — cannot reach the backend at localhost:8080.'
          : 'Server validation failed — the server returned an error.',
      );
    }
  }

  /** The placement suggestion for an issue, if the backend returned one for any of its objects. */
  suggestionFor(issue: ValidationIssueDto): { objectId: string; position: [number, number, number] } | null {
    const result = this.serverResult();
    if (!result) return null;
    // The backend reports the involved objects as an objectIds[] array;
    // a singular issue.objectId is only a legacy fallback and is usually absent.
    const involved = issue.objectIds?.length ? issue.objectIds : issue.objectId ? [issue.objectId] : [];
    if (involved.length === 0) return null;
    const suggestion = result.suggestions.find((s) => s.objectId !== undefined && involved.includes(s.objectId));
    if (!suggestion || !suggestion.objectId) return null;
    const position = suggestion.position ?? suggestion.suggestedPosition;
    if (!position) return null;
    return { objectId: suggestion.objectId, position };
  }

  async applySuggestion(suggestion: { objectId: string; position: [number, number, number] }): Promise<void> {
    if (this.locked()) return;
    this.applyingId.set(suggestion.objectId);
    try {
      await this.sync.applySuggestedPosition(suggestion.objectId, suggestion.position);
      // Re-run validation so the fixed issue disappears from the list.
      await this.runServerValidation();
    } finally {
      this.applyingId.set(null);
    }
  }
}

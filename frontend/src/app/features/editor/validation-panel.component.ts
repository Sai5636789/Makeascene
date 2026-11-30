import { Component, computed, inject } from '@angular/core';
import { SceneStateService } from '../../core/services/scene-state.service';
import { validateScene } from '../../core/services/validation.service';

@Component({
  selector: 'app-validation-panel',
  template: `
    <div class="validation">
      @if (issues().length === 0) {
        <p class="clean">✓ Scene is valid — no issues found.</p>
        <p class="muted">Checks run live: empty scene, zero-scale objects, duplicate names, objects below y=0.</p>
      } @else {
        <p class="summary" role="status">{{ issues().length }} issue{{ issues().length === 1 ? '' : 's' }} found</p>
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
  `,
  styles: [`
    .validation { padding: 12px; font-size: 12px; }
    .clean { color: var(--sm-ok); margin: 0 0 8px; }
    .muted { color: var(--sm-text-faint); margin: 0; line-height: 1.5; }
    .summary { color: var(--sm-warn); font-weight: 600; margin: 0 0 8px; }
    ul { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 6px; }
    .issue { display: flex; gap: 8px; align-items: flex-start; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 5px; padding: 8px; line-height: 1.4; }
    .issue.clickable { cursor: pointer; }
    .issue.clickable:hover { border-color: var(--sm-warn); }
    .warn-dot { flex-shrink: 0; width: 16px; height: 16px; border-radius: 50%; background: var(--sm-warn); color: #14161a; font-size: 11px; font-weight: 700; display: inline-flex; align-items: center; justify-content: center; margin-top: 1px; }
  `],
})
export class ValidationPanelComponent {
  private readonly state = inject(SceneStateService);
  readonly issues = computed(() => validateScene(this.state.scene()));

  selectIssue(objectId?: string): void {
    if (objectId) this.state.select(objectId);
  }
}

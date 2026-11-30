import { Component } from '@angular/core';

@Component({
  selector: 'app-ai-agent-panel',
  template: `
    <div class="agent">
      <div class="agent-unavailable" role="status">
        <h3>AI Agent — unavailable</h3>
        <p>Agent arrives Day 2 — no backend agent yet.</p>
        <p class="muted">From Day 2 you will be able to describe a scene in plain language and watch the agent build it here, tool call by tool call.</p>
      </div>
      <div class="chat-disabled" aria-disabled="true">
        <input type="text" placeholder="Describe the scene you want…" disabled aria-label="Agent prompt (disabled)" />
        <button type="button" disabled title="Agent arrives Day 2 — no backend agent yet">Send</button>
      </div>
    </div>
  `,
  styles: [`
    .agent { padding: 12px; display: flex; flex-direction: column; gap: 12px; height: 100%; }
    .agent-unavailable { background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 6px; padding: 12px; }
    .agent-unavailable h3 { font-size: 13px; margin: 0 0 6px; }
    .agent-unavailable p { margin: 0 0 6px; font-size: 12px; }
    .muted { color: var(--sm-text-faint); }
    .chat-disabled { display: flex; gap: 6px; margin-top: auto; }
    .chat-disabled input { flex: 1; padding: 7px 8px; background: var(--sm-bg); border: 1px solid var(--sm-border); border-radius: 4px; color: var(--sm-text-faint); }
    .chat-disabled button { padding: 7px 12px; background: var(--sm-surface-3); border: 1px solid var(--sm-border); border-radius: 4px; color: var(--sm-text-faint); cursor: not-allowed; }
  `],
})
export class AiAgentPanelComponent {}

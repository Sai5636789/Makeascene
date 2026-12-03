package com.scenemind.agent;

/** Lifecycle of an async agent run. {@link #isTerminal()} gates cancellation (409 once terminal). */
public enum AgentRunStatus {
  QUEUED, RUNNING, VALIDATING, COMPLETED, FAILED, CANCELLED, PARTIALLY_COMPLETED;

  public boolean isTerminal() {
    return this == COMPLETED || this == FAILED || this == CANCELLED || this == PARTIALLY_COMPLETED;
  }
}

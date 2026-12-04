package com.scenemind.common;

import java.util.UUID;

/**
 * Thrown when a human mutation targets a scene that currently has an
 * active agent run (QUEUED, RUNNING or VALIDATING). Rendered as a
 * structured 409 with code {@code ACTIVE_AGENT_RUN} (see
 * {@link ActiveAgentRunBody}) so the editor can tell the user to wait for
 * the run to finish or cancel it, instead of letting a drag and an agent
 * update race silently. The agent's own tool calls never throw this: they
 * run inside {@link AgentExecutionContext#runAsAgent} and bypass the guard.
 */
public class ActiveAgentRunException extends RuntimeException {
  private final UUID sceneId;
  private final UUID runId;

  public ActiveAgentRunException(UUID sceneId, UUID runId) {
    super("Scene " + sceneId + " is being edited by active agent run " + runId
        + "; human edits are blocked until the run finishes or is cancelled");
    this.sceneId = sceneId;
    this.runId = runId;
  }

  public UUID getSceneId() { return sceneId; }
  public UUID getRunId() { return runId; }
}

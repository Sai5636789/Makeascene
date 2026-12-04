package com.scenemind.common;

import java.time.Instant;
import java.util.UUID;

/** Structured 409 body for the active-run guard: carries the blocking run id so the client can poll/cancel it. */
public record ActiveAgentRunBody(Instant timestamp, int status, String error, String code, String message,
                                 UUID sceneId, UUID runId, String path) {
  public static ActiveAgentRunBody of(String message, UUID sceneId, UUID runId, String path) {
    return new ActiveAgentRunBody(Instant.now(), 409, "Conflict", "ACTIVE_AGENT_RUN", message, sceneId, runId, path);
  }
}

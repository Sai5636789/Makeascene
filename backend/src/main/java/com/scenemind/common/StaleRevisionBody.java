package com.scenemind.common;
import java.time.Instant;

/** Structured 409 body for stale revisions: carries the current revision so the client can re-read and retry. */
public record StaleRevisionBody(Instant timestamp, int status, String error, String code, String message,
                                int currentRevision, String path) {
  public static StaleRevisionBody of(String message, int currentRevision, String path) {
    return new StaleRevisionBody(Instant.now(), 409, "Conflict", "STALE_REVISION", message, currentRevision, path);
  }
}

package com.scenemind.common;

/** Thrown when a mutation carries a revision that is not the stored one. */
public class StaleRevisionException extends RuntimeException {
  private final int currentRevision;

  public StaleRevisionException(int expectedRevision, int currentRevision) {
    super("Stale revision: client sent " + expectedRevision + " but current revision is " + currentRevision);
    this.currentRevision = currentRevision;
  }

  public int getCurrentRevision() { return currentRevision; }
}

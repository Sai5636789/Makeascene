package com.scenemind.scenes;

import java.util.Optional;
import java.util.UUID;

/**
 * What the scene domain needs to know about agent runs: is there an active
 * run on this scene, and which one? Defined here (in the scenes package)
 * so {@link SceneDomainService} does not depend on the agent package — the
 * implementation lives in {@code com.scenemind.agent} and answers from
 * {@code agent_runs}. Active means QUEUED, RUNNING or VALIDATING; terminal
 * runs (COMPLETED, FAILED, CANCELLED, PARTIALLY_COMPLETED) never block.
 */
public interface ActiveAgentRunChecker {
  /** The id of the newest active run on the scene, if any. */
  Optional<UUID> activeRunIdForScene(UUID sceneId);
}

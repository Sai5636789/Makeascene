package com.scenemind.agent;

import com.scenemind.scenes.ActiveAgentRunChecker;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * The {@link ActiveAgentRunChecker} implementation: answers from
 * {@code agent_runs}. Active means QUEUED, RUNNING or VALIDATING — the
 * states in which the orchestrator may still mutate the scene. Kept in the
 * agent package so the scenes package never imports the agent package.
 */
@Component
public class AgentRunActiveChecker implements ActiveAgentRunChecker {
  private static final List<AgentRunStatus> ACTIVE =
      List.of(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.VALIDATING);

  private final AgentRunRepository runs;

  public AgentRunActiveChecker(AgentRunRepository runs) {
    this.runs = runs;
  }

  @Override
  public Optional<UUID> activeRunIdForScene(UUID sceneId) {
    return runs.findFirstBySceneIdAndStatusInOrderByCreatedAtDesc(sceneId, ACTIVE)
        .map(AgentRun::getId);
  }
}

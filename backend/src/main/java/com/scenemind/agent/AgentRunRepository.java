package com.scenemind.agent;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface AgentRunRepository extends JpaRepository<AgentRun, UUID> {
  List<AgentRun> findBySceneIdOrderByCreatedAtDesc(UUID sceneId);

  /** Newest active (QUEUED/RUNNING/VALIDATING) run on a scene, for the human-mutation guard. */
  Optional<AgentRun> findFirstBySceneIdAndStatusInOrderByCreatedAtDesc(UUID sceneId,
                                                                       List<AgentRunStatus> statuses);
}

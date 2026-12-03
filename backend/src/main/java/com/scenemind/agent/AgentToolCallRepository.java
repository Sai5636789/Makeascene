package com.scenemind.agent;

import org.springframework.data.jpa.repository.JpaRepository;
import java.util.List;
import java.util.UUID;

public interface AgentToolCallRepository extends JpaRepository<AgentToolCall, UUID> {
  List<AgentToolCall> findByAgentRunIdOrderByCreatedAtAsc(UUID agentRunId);

  long countByAgentRunId(UUID agentRunId);
}

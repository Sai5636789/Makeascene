package com.scenemind.agent;

import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;

/**
 * One persisted tool call inside an agent run: the validated arguments that
 * were actually sent, the structured result (or the error), how long the
 * call took, and its outcome. Never stores secrets or tokens — arguments
 * and results are scene data only. A row with {@code executed=false}
 * semantics is represented by status ERROR plus an error message (e.g. a
 * call rejected by argument validation, or a repeated failed call aborted
 * before execution); no such row ever claims a result it did not get.
 */
@Entity
@Table(name = "agent_tool_calls")
public class AgentToolCall {
  @Id
  private UUID id = UUID.randomUUID();

  @Column(name = "agent_run_id", nullable = false)
  private UUID agentRunId;

  @Column(name = "tool_name", nullable = false, length = 200)
  private String toolName;

  /** Validated arguments as JSON (stored in the JSONB column). */
  @Column(columnDefinition = "jsonb")
  @JdbcTypeCode(SqlTypes.JSON)
  private String arguments;

  /** Structured result as JSON (stored in the JSONB column); null when the call failed. */
  @Column(name = "result", columnDefinition = "jsonb")
  @JdbcTypeCode(SqlTypes.JSON)
  private String result;

  /** OK or ERROR. */
  @Column(length = 20)
  private String status;

  @Column(name = "duration_ms")
  private Long durationMs;

  @Column(columnDefinition = "TEXT")
  private String error;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  public UUID getId() { return id; }
  public void setId(UUID id) { this.id = id; }
  public UUID getAgentRunId() { return agentRunId; }
  public void setAgentRunId(UUID agentRunId) { this.agentRunId = agentRunId; }
  public String getToolName() { return toolName; }
  public void setToolName(String toolName) { this.toolName = toolName; }
  public String getArguments() { return arguments; }
  public void setArguments(String arguments) { this.arguments = arguments; }
  public String getResult() { return result; }
  public void setResult(String result) { this.result = result; }
  public String getStatus() { return status; }
  public void setStatus(String status) { this.status = status; }
  public Long getDurationMs() { return durationMs; }
  public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
  public String getError() { return error; }
  public void setError(String error) { this.error = error; }
  public Instant getCreatedAt() { return createdAt; }
}

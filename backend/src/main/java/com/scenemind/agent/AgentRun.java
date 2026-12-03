package com.scenemind.agent;

import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;

/**
 * One async agent run: a user prompt executed against one scene by the
 * orchestrator ({@link AgentRunService}). Status is a plain string column
 * (V1 used free-form values); the service only ever writes values from
 * {@link AgentRunStatus}.
 */
@Entity
@Table(name = "agent_runs")
public class AgentRun {
  @Id
  private UUID id = UUID.randomUUID();

  @Column(name = "project_id")
  private UUID projectId;

  @Column(name = "scene_id")
  private UUID sceneId;

  @Column(nullable = false, length = 50)
  @Enumerated(EnumType.STRING)
  private AgentRunStatus status = AgentRunStatus.QUEUED;

  @Column(columnDefinition = "TEXT")
  private String prompt;

  /** Legacy V1 column; the orchestrator writes the human-readable outcome to {@link #summary}. */
  @Column(name = "result", columnDefinition = "TEXT")
  private String result;

  @Column(columnDefinition = "TEXT")
  private String summary;

  @Column(columnDefinition = "TEXT")
  private String error;

  @Column(name = "started_at")
  private Instant startedAt;

  @Column(name = "finished_at")
  private Instant finishedAt;

  @Column(name = "duration_ms")
  private Long durationMs;

  @Column(name = "tool_call_count", nullable = false)
  private int toolCallCount = 0;

  @Column(name = "created_at", nullable = false)
  private Instant createdAt = Instant.now();

  @Column(name = "updated_at", nullable = false)
  private Instant updatedAt = Instant.now();

  public UUID getId() { return id; }
  public void setId(UUID id) { this.id = id; }
  public UUID getProjectId() { return projectId; }
  public void setProjectId(UUID projectId) { this.projectId = projectId; }
  public UUID getSceneId() { return sceneId; }
  public void setSceneId(UUID sceneId) { this.sceneId = sceneId; }
  public AgentRunStatus getStatus() { return status; }
  public void setStatus(AgentRunStatus status) { this.status = status; }
  public String getPrompt() { return prompt; }
  public void setPrompt(String prompt) { this.prompt = prompt; }
  public String getResult() { return result; }
  public void setResult(String result) { this.result = result; }
  public String getSummary() { return summary; }
  public void setSummary(String summary) { this.summary = summary; }
  public String getError() { return error; }
  public void setError(String error) { this.error = error; }
  public Instant getStartedAt() { return startedAt; }
  public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
  public Instant getFinishedAt() { return finishedAt; }
  public void setFinishedAt(Instant finishedAt) { this.finishedAt = finishedAt; }
  public Long getDurationMs() { return durationMs; }
  public void setDurationMs(Long durationMs) { this.durationMs = durationMs; }
  public int getToolCallCount() { return toolCallCount; }
  public void setToolCallCount(int toolCallCount) { this.toolCallCount = toolCallCount; }
  public Instant getCreatedAt() { return createdAt; }
  public Instant getUpdatedAt() { return updatedAt; }
  public void touch() { this.updatedAt = Instant.now(); }
}

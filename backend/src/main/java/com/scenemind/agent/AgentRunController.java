package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.scenes.Scene;
import com.scenemind.scenes.SceneDomainService;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;

import java.util.List;
import java.util.UUID;

/**
 * Agent-run REST API (see docs/agent-runs.md). All routes are owner-scoped
 * through the scene's project exactly like the scene APIs: a run whose
 * scene belongs to another user reads as 404, never 403-with-a-leak.
 *
 * <p>The raw JWT is taken from the request's {@code Authorization} header
 * and handed to the async run so its MCP client can authenticate as the
 * calling user. It is never persisted or logged.
 */
@RestController
public class AgentRunController {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final AgentRunService runs;
  private final SceneDomainService scenes;

  public AgentRunController(AgentRunService runs, SceneDomainService scenes) {
    this.runs = runs;
    this.scenes = scenes;
  }

  public record CreateRunRequest(
      @NotBlank(message = "prompt is required")
      @Size(max = 4000, message = "prompt must be at most 4000 characters")
      String prompt) {}

  public record AgentRunResponse(UUID id, UUID sceneId, UUID projectId, String status,
                                 String prompt, String summary, String error,
                                 int toolCallCount, Long durationMs,
                                 java.time.Instant startedAt, java.time.Instant finishedAt,
                                 java.time.Instant createdAt, java.time.Instant updatedAt) {}

  public record AgentToolCallResponse(UUID id, String toolName, JsonNode arguments, JsonNode result,
                                      String status, Long durationMs, String error,
                                      java.time.Instant createdAt) {}

  @PostMapping("/api/v1/scenes/{sceneId}/agent-runs")
  @ResponseStatus(HttpStatus.ACCEPTED)
  public AgentRunResponse create(@RequestAttribute("userId") UUID userId,
                                 @PathVariable UUID sceneId,
                                 @RequestHeader("Authorization") String authorization,
                                 @Valid @RequestBody CreateRunRequest req) {
    Scene scene = scenes.get(sceneId, userId);
    AgentRun run = runs.createRun(scene, req.prompt());
    runs.executeRun(run.getId(), sceneId, userId, bearerToken(authorization));
    return toResponse(run);
  }

  @GetMapping("/api/v1/agent-runs/{runId}")
  public AgentRunResponse get(@RequestAttribute("userId") UUID userId, @PathVariable UUID runId) {
    return toResponse(runs.getRun(runId, userId));
  }

  @PostMapping("/api/v1/agent-runs/{runId}/cancel")
  public AgentRunResponse cancel(@RequestAttribute("userId") UUID userId, @PathVariable UUID runId) {
    return toResponse(runs.cancelRun(runId, userId));
  }

  @GetMapping("/api/v1/agent-runs/{runId}/tools")
  public List<AgentToolCallResponse> tools(@RequestAttribute("userId") UUID userId,
                                           @PathVariable UUID runId) {
    return runs.listToolCalls(runId, userId).stream().map(this::toToolResponse).toList();
  }

  @GetMapping("/api/v1/scenes/{sceneId}/agent-runs")
  public List<AgentRunResponse> listForScene(@RequestAttribute("userId") UUID userId,
                                             @PathVariable UUID sceneId) {
    return runs.listRunsForScene(sceneId, userId).stream().map(this::toResponse).toList();
  }

  private AgentRunResponse toResponse(AgentRun run) {
    return new AgentRunResponse(run.getId(), run.getSceneId(), run.getProjectId(),
        run.getStatus().name(), run.getPrompt(), run.getSummary(), run.getError(),
        (int) runs.toolCallCount(run.getId()), run.getDurationMs(),
        run.getStartedAt(), run.getFinishedAt(), run.getCreatedAt(), run.getUpdatedAt());
  }

  private AgentToolCallResponse toToolResponse(AgentToolCall call) {
    return new AgentToolCallResponse(call.getId(), call.getToolName(),
        parseJson(call.getArguments()), parseJson(call.getResult()),
        call.getStatus(), call.getDurationMs(), call.getError(), call.getCreatedAt());
  }

  private static JsonNode parseJson(String json) {
    if (json == null) return null;
    try {
      return MAPPER.readTree(json);
    } catch (Exception e) {
      return MAPPER.createObjectNode().put("text", json);
    }
  }

  private static String bearerToken(String authorization) {
    if (authorization == null) throw new IllegalStateException("Missing Authorization header");
    String token = authorization.trim();
    if (token.toLowerCase().startsWith("bearer ")) token = token.substring(7).trim();
    return token;
  }
}

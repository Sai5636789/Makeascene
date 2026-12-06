package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.agent.AgentLlmClient.Decision;
import com.scenemind.agent.AgentLlmClient.Turn;
import com.scenemind.common.ActiveAgentRunException;
import com.scenemind.common.AgentExecutionContext;
import com.scenemind.scenes.Scene;
import com.scenemind.scenes.SceneDomainService;
import com.scenemind.scenes.SceneRepository;
import com.scenemind.realtime.SceneEvent;
import com.scenemind.realtime.SceneEventPublisher;
import com.scenemind.realtime.SceneEventType;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * The agent orchestrator: runs a user prompt against one scene asynchronously.
 *
 * <p>Flow per run: probe Ollama reachability first (an unreachable model
 * fails the run before any checkpoint is written, so the scene revision
 * is untouched) → write a pre-run checkpoint (so the pre-run state is
 * always restorable) → mark RUNNING → build a per-run genuine MCP client (the
 * calling user's JWT as Bearer) → discover the live tools → loop: ask the
 * model for one structured decision, validate it against the <em>discovered</em>
 * schemas, execute it <em>only</em> through the MCP client, persist an
 * {@link AgentToolCall} row per attempt. On DONE the orchestrator calls
 * {@code validate_layout} itself (status VALIDATING); VALID → COMPLETED,
 * issues → the model gets up to {@code max-validation-rounds} correction
 * rounds; issues remaining afterwards → PARTIALLY_COMPLETED with the issues
 * listed; tool failures → FAILED. A COMPLETED run writes a post-run
 * checkpoint, so the post-run state is itself a restore point. Checkpoints
 * run as the agent (they bypass the active-run guard — the run itself is
 * active while they execute); a failed pre-run checkpoint fails the run
 * before the model is consulted, while a failed post-run checkpoint is
 * logged and never overturns a COMPLETED run. The reachability probe only
 * covers "Ollama is already down when the run starts": Ollama can still
 * go down between the probe and the first model call (or be up while the
 * model is missing), in which case the run fails after the checkpoint
 * exactly as before.
 *
 * <p>Hard rules, enforced here (not trusted to the model):
 * <ul>
 *   <li>The agent NEVER calls {@code SceneDomainService} / {@code SceneMcpTools}
 *       directly — every mutation goes over the MCP protocol via {@link McpAgentClient}.
 *   <li>Unknown tool names, missing required arguments, wrong types and unknown
 *       properties are rejected before execution and recorded as failed attempts.
 *   <li>A repeated identical failed call (same tool + canonical arguments) is
 *       aborted before execution and recorded with a warning.
 *   <li>No chain-of-thought is persisted: only decisions, tool calls, results,
 *       warnings and status. No secrets or tokens are ever logged or stored.
 *   <li>A {@code STALE_REVISION} error triggers an automatic
 *       {@code get_scene_context} re-read so the model can retry with the
 *       current revision.
 *   <li>Ollama unreachable → FAILED with an error starting "Ollama is unavailable"
 *       (same wording family as {@link AgentService}).
 * </ul>
 *
 * <p>Runs execute on the dedicated {@code agentRunExecutor} pool (see
 * {@link AgentAsyncConfig}); the request thread only ever returns 202.
 * Cancellation is cooperative: {@link #cancelRun} sets a flag and marks the
 * run CANCELLED in the database; the loop checks the flag between steps and
 * stops promptly, keeping the tool calls made so far. All run mutations are
 * serialized on a per-run lock so a cancel landing mid-run cannot be
 * overwritten by a stale in-flight save.
 */
@Service
public class AgentRunService {
  private static final Logger log = LoggerFactory.getLogger(AgentRunService.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final int HISTORY_TOOL_RESULT_CHARS = 4000;

  /** The system prompt: exact operating rules for the model (see docs/agent-runs.md). */
  public static final String SYSTEM_PROMPT = """
      You are the SceneMind scene-building agent. You edit a 3D scene only by calling the MCP tools listed in the user message. You cannot edit the scene any other way.
      - Inspect the scene first with get_scene_context before planning any edit.
      - Units are meters; rotations are radians; object pivots are the geometric center of the bounding box.
      - Use only real asset IDs returned by search_assets — never invent asset IDs.
      - Always use the current revision as expectedRevision. After a STALE_REVISION error, re-read the scene with get_scene_context and retry with the current revision.
      - Respect room bounds: keep objects inside the room and never intersect walls.
      - Never remove objects unrelated to the request.
      - After construction, call validate_layout and correct any collisions it reports.
      - Never claim success when a tool failed; if a tool reports an error, say so and try a different approach instead of pretending it worked.
      - Explain operations the tools cannot do instead of pretending to do them.
      - End with a concise final summary of what changed.""";

  private final AgentRunRepository runs;
  private final AgentToolCallRepository toolCalls;
  private final SceneDomainService scenes;
  private final SceneRepository sceneRepo;
  private final AgentLlmClient llm;
  private final AgentProperties props;
  private final SceneEventPublisher events;

  /** Cancellation flags, one per run currently (or recently) executing. */
  private final ConcurrentHashMap<UUID, AtomicBoolean> cancelFlags = new ConcurrentHashMap<>();
  /** Per-run locks serializing run mutations (async thread vs. cancel endpoint). */
  private final ConcurrentHashMap<UUID, Object> runLocks = new ConcurrentHashMap<>();
  /** Per-scene locks serializing run creation, so two concurrent create calls cannot both pass the active-run check. */
  private final ConcurrentHashMap<UUID, Object> sceneLocks = new ConcurrentHashMap<>();
  /** The statuses in which a run counts as active (same set as {@link AgentRunActiveChecker}). */
  private static final List<AgentRunStatus> ACTIVE_STATUSES =
      List.of(AgentRunStatus.QUEUED, AgentRunStatus.RUNNING, AgentRunStatus.VALIDATING);

  public AgentRunService(AgentRunRepository runs, AgentToolCallRepository toolCalls,
                         SceneDomainService scenes, SceneRepository sceneRepo,
                         AgentLlmClient llm, AgentProperties props,
                         SceneEventPublisher events) {
    this.runs = runs;
    this.toolCalls = toolCalls;
    this.scenes = scenes;
    this.sceneRepo = sceneRepo;
    this.llm = llm;
    this.props = props;
    this.events = events;
  }

  // ---- creation / reads (request thread) ----

  /**
   * Creates a QUEUED run for an already ownership-checked scene. Does not start it.
   * Rejects a second run while one is already active (QUEUED/RUNNING/VALIDATING)
   * on the same scene with 409 {@code ACTIVE_AGENT_RUN} carrying the active
   * run id — one run per scene at a time, so two runs can never race the
   * scene revision or each other's checkpoints. Creation is serialized on
   * a per-scene lock, so two concurrent requests cannot both pass the
   * check on this instance; across backend instances the check is
   * best-effort (no DB-level guard — see docs/agent-runs.md).
   */
  public AgentRun createRun(Scene scene, String prompt) {
    synchronized (lockForScene(scene.getId())) {
      Optional<AgentRun> active = runs.findFirstBySceneIdAndStatusInOrderByCreatedAtDesc(
          scene.getId(), ACTIVE_STATUSES);
      if (active.isPresent()) {
        throw new ActiveAgentRunException(scene.getId(), active.get().getId());
      }
      AgentRun run = new AgentRun();
      run.setProjectId(scene.getProjectId());
      run.setSceneId(scene.getId());
      run.setStatus(AgentRunStatus.QUEUED);
      run.setPrompt(prompt);
      return runs.save(run);
    }
  }

  /** Owner-scoped load: a run whose scene belongs to someone else reads as 404. */
  public AgentRun getRun(UUID runId, UUID ownerId) {
    AgentRun run = runs.findById(runId)
        .orElseThrow(() -> new NoSuchElementException("Agent run not found"));
    scenes.get(run.getSceneId(), ownerId);
    return run;
  }

  public List<AgentRun> listRunsForScene(UUID sceneId, UUID ownerId) {
    scenes.get(sceneId, ownerId);
    return runs.findBySceneIdOrderByCreatedAtDesc(sceneId);
  }

  public List<AgentToolCall> listToolCalls(UUID runId, UUID ownerId) {
    AgentRun run = getRun(runId, ownerId);
    return toolCalls.findByAgentRunIdOrderByCreatedAtAsc(run.getId());
  }

  public long toolCallCount(UUID runId) {
    return toolCalls.countByAgentRunId(runId);
  }

  // ---- cancellation (request thread) ----

  /**
   * Cancels a run: sets the cooperative flag and marks the row CANCELLED
   * immediately (with the tool calls made so far kept). 409 when the run is
   * already terminal. The async loop, if still alive, observes the flag at
   * its next step and stops without overwriting the CANCELLED status.
   */
  public AgentRun cancelRun(UUID runId, UUID ownerId) {
    synchronized (lockFor(runId)) {
      AgentRun run = getRun(runId, ownerId);
      if (run.getStatus().isTerminal()) {
        throw new ResponseStatusException(HttpStatus.CONFLICT,
            "Agent run is already " + run.getStatus() + " and cannot be cancelled");
      }
      cancelFlags.computeIfAbsent(runId, k -> new AtomicBoolean()).set(true);
      run.setStatus(AgentRunStatus.CANCELLED);
      run.setFinishedAt(Instant.now());
      run.setDurationMs(durationMs(run));
      run.setToolCallCount((int) toolCalls.countByAgentRunId(runId));
      run.touch();
      AgentRun saved = runs.save(run);
      log.info("agent run={} cancelled by owner", runId);
      publishAgentEvent(SceneEventType.AGENT_CANCELLED, saved,
          terminalPayload(saved, null, null));
      return saved;
    }
  }

  // ---- execution (async, dedicated pool) ----

  @Async(AgentAsyncConfig.AGENT_RUN_EXECUTOR)
  public void executeRun(UUID runId, UUID sceneId, UUID ownerId, String jwt) {
    AgentRun run = runs.findById(runId).orElse(null);
    if (run == null) return;
    synchronized (lockFor(runId)) {
      run = runs.findById(runId).orElse(null);
      if (run == null || run.getStatus() != AgentRunStatus.QUEUED) return; // cancelled before start
      run.setStatus(AgentRunStatus.RUNNING);
      run.setStartedAt(Instant.now());
      run.touch();
      runs.save(run);
    }
    ObjectNode startedPayload = SceneEvent.newPayload();
    startedPayload.put("status", AgentRunStatus.RUNNING.name());
    startedPayload.put("prompt", run.getPrompt());
    publishAgentEvent(SceneEventType.AGENT_STARTED, run, startedPayload);
    String prompt = run.getPrompt();
    log.info("agent run={} scene={} started", runId, sceneId);

    Instant deadline = Instant.now().plus(props.getRunTimeout());
    List<Turn> history = new ArrayList<>();
    Set<String> failedKeys = new HashSet<>();
    List<String> warnings = new ArrayList<>();
    int toolCallCount = 0;
    int iterations = 0;
    int validationRounds = 0;
    JsonNode lastValidation = null;
    AgentRunStatus outcome = null;
    String summary = null;
    String error = null;

    try (McpAgentClient mcp = McpAgentClient.connect(props.getMcpBaseUrl(), jwt)) {
      // Reachability probe BEFORE the pre-run checkpoint: when Ollama is
      // already down, the run fails here with the "Ollama is unavailable"
      // error and no checkpoint is written, so the scene revision is
      // untouched (previously the checkpoint bumped a fresh scene 0 → 1
      // even for a run that failed immediately). The probe cannot cover
      // Ollama going down between here and the first model call, or a
      // missing model — those still fail after the checkpoint.
      llm.reachabilityError().ifPresent(msg -> { throw new OllamaPrecheckException(msg); });
      // Checkpoint BEFORE the run starts, so the pre-run state is always
      // recoverable (restore endpoint) even if the run fails, is cancelled
      // or times out. Runs as the agent: this run is already RUNNING, so an
      // unmarked checkpoint would trip the active-run guard on itself. A
      // failure here aborts the run before the model is consulted.
      Scene current = scenes.get(sceneId, ownerId);
      try {
        AgentExecutionContext.runAsAgent(() ->
            scenes.checkpoint(sceneId, ownerId, current.getRevision(), "Checkpoint before agent run " + runId));
      } catch (Exception e) {
        throw new IllegalStateException("Pre-run checkpoint failed: " + rootMessage(e), e);
      }
      List<McpAgentClient.DiscoveredTool> tools = mcp.listTools();
      Map<String, McpAgentClient.DiscoveredTool> byName = new HashMap<>();
      for (McpAgentClient.DiscoveredTool t : tools) byName.put(t.name(), t);
      log.info("agent run={} discovered {} tools: {}", runId, tools.size(),
          tools.stream().map(McpAgentClient.DiscoveredTool::name).sorted().toList());

      while (outcome == null) {
        if (isCancelled(runId)) { outcome = AgentRunStatus.CANCELLED; break; }
        if (isRunGone(runId)) { outcome = AgentRunStatus.CANCELLED; break; }
        if (Instant.now().isAfter(deadline)) {
          error = "Agent run timed out after " + props.getRunTimeout().toSeconds() + "s";
          outcome = AgentRunStatus.FAILED;
          break;
        }
        if (iterations >= props.getMaxIterations()) {
          summary = "Stopped at the max-iterations limit (" + props.getMaxIterations()
              + ") with the request incomplete; " + toolCallCount + " tool calls made.";
          outcome = AgentRunStatus.PARTIALLY_COMPLETED;
          break;
        }
        if (toolCallCount >= props.getMaxToolCalls()) {
          summary = "Stopped at the max-tool-calls limit (" + props.getMaxToolCalls()
              + ") with the request incomplete; no further tool calls were made.";
          outcome = AgentRunStatus.PARTIALLY_COMPLETED;
          break;
        }

        Decision decision;
        try {
          decision = llm.nextTurn(new AgentLlmClient.LlmRequest(
              sceneId, SYSTEM_PROMPT, prompt, tools, List.copyOf(history)));
        } catch (AgentLlmClient.LlmUnavailableException e) {
          error = e.getMessage();
          outcome = AgentRunStatus.FAILED;
          break;
        }
        iterations++;

        if (decision instanceof Decision.Done done) {
          ValidationOutcome validation = validateNow(runId, sceneId, mcp, toolCallCount);
          toolCallCount = validation.toolCallCount();
          validationRounds++;
          if (validation.failed()) {
            error = validation.error();
            outcome = AgentRunStatus.FAILED;
          } else if (validation.valid()) {
            summary = composeSummary(done.summary(), toolCallCount, "Layout validation: VALID.");
            outcome = AgentRunStatus.COMPLETED;
          } else if (validationRounds >= props.getMaxValidationRounds()) {
            lastValidation = validation.result();
            summary = composeSummary(done.summary(), toolCallCount,
                "Layout validation still reports issues after " + validationRounds
                    + " validation round(s): " + issuesText(validation.result()));
            outcome = AgentRunStatus.PARTIALLY_COMPLETED;
          } else {
            lastValidation = validation.result();
            history.add(new Turn("assistant", "DONE: " + done.summary()));
            history.add(new Turn("tool",
                "validate_layout reported issues (round " + validationRounds + "): "
                    + issuesText(validation.result())
                    + " Correct the layout with the tools, then answer DONE again."));
          }
          continue;
        }

        Decision.CallTool call = (Decision.CallTool) decision;
        toolCallCount = executeModelCall(runId, sceneId, call, byName, mcp, history,
            failedKeys, warnings, toolCallCount, deadline);
      }
    } catch (AgentLlmClient.LlmUnavailableException e) {
      if (outcome == null) { error = e.getMessage(); outcome = AgentRunStatus.FAILED; }
    } catch (OllamaPrecheckException e) {
      // Ollama was already down when the run started: fail before any
      // checkpoint was written (no revision bump, no tool calls).
      if (outcome == null) { error = e.getMessage(); outcome = AgentRunStatus.FAILED; }
    } catch (RunGoneException e) {
      // The run (or its scene/project) was deleted mid-run — e.g. the owner
      // deleted the project while the run was executing. There is no row
      // left to finish, so stop quietly instead of failing loudly.
      log.info("agent run={} aborted: {}", runId, e.getMessage());
      if (outcome == null) { outcome = AgentRunStatus.CANCELLED; }
    } catch (InterruptedException e) {
      Thread.currentThread().interrupt();
      if (outcome == null) { outcome = AgentRunStatus.CANCELLED; }
    } catch (Exception e) {
      if (outcome == null) {
        if (isCancelled(runId)) {
          outcome = AgentRunStatus.CANCELLED;
        } else {
          error = "Agent run failed: " + rootMessage(e);
          outcome = AgentRunStatus.FAILED;
        }
      }
    }

    if (outcome == AgentRunStatus.CANCELLED || isCancelled(runId)) {
      outcome = AgentRunStatus.CANCELLED;
      summary = null;
      error = null;
    }
    if (!warnings.isEmpty() && summary != null) {
      summary += " Warnings: " + String.join(" ", warnings);
    }
    if (outcome == AgentRunStatus.COMPLETED) {
      // Checkpoint AFTER a successful run, so the post-run state is itself
      // a restore point. Best-effort: the run already succeeded, so a
      // checkpoint failure is logged, never reported as a run failure.
      try {
        Scene current = scenes.get(sceneId, ownerId);
        AgentExecutionContext.runAsAgent(() ->
            scenes.checkpoint(sceneId, ownerId, current.getRevision(),
                "Checkpoint after agent run " + runId + " (COMPLETED)"));
      } catch (Exception e) {
        log.warn("agent run={} post-run checkpoint failed (run stays COMPLETED): {}", runId, rootMessage(e));
      }
    }
    finishRun(runId, outcome, summary, error, toolCallCount);
    log.info("agent run={} finished status={} toolCalls={}", runId, outcome, toolCallCount);
  }

  /**
   * Validates and (if valid) executes one model-proposed call, persisting
   the attempt either way. Returns the updated tool-call count. A
   {@code STALE_REVISION} result triggers an automatic
   {@code get_scene_context} re-read (also persisted and counted) so the
   model can retry with the current revision.
   */
  private int executeModelCall(UUID runId, UUID sceneId, Decision.CallTool call,
                               Map<String, McpAgentClient.DiscoveredTool> byName,
                               McpAgentClient mcp, List<Turn> history,
                               Set<String> failedKeys, List<String> warnings,
                               int toolCallCount, Instant deadline) throws InterruptedException {
    String toolName = call.toolName() == null ? "" : call.toolName();
    JsonNode args = call.arguments() == null ? MAPPER.createObjectNode() : call.arguments();
    McpAgentClient.DiscoveredTool tool = byName.get(toolName);
    history.add(new Turn("assistant", "CALL_TOOL " + toolName + " " + truncate(args.toString(), 1000)));
    publishToolEvent(runId, SceneEventType.TOOL_STARTED, toolName, args, null, 0L, null);

    if (tool == null) {
      String err = "Unknown tool '" + toolName + "': not among the tools discovered from the MCP server; call not executed.";
      persistToolCall(runId, toolName, args, null, "ERROR", 0L, err);
      publishToolEvent(runId, SceneEventType.TOOL_FAILED, toolName, args, null, 0L, err);
      history.add(new Turn("tool", "ERROR: " + err));
      return toolCallCount + 1;
    }
    ToolArgumentValidator.ValidationResult valid = ToolArgumentValidator.validate(tool, args);
    if (!valid.valid()) {
      String err = "Invalid arguments for tool '" + toolName + "': " + valid.error() + " Call not executed.";
      persistToolCall(runId, toolName, args, null, "ERROR", 0L, err);
      publishToolEvent(runId, SceneEventType.TOOL_FAILED, toolName, args, null, 0L, err);
      history.add(new Turn("tool", "ERROR: " + err));
      return toolCallCount + 1;
    }
    String key = toolName + "\n" + ToolArgumentValidator.canonicalize(args);
    if (failedKeys.contains(key)) {
      String warn = "Repeated failed call to '" + toolName
          + "' with identical arguments was aborted before execution.";
      warnings.add(warn);
      persistToolCall(runId, toolName, args, null, "ERROR", 0L, warn);
      publishToolEvent(runId, SceneEventType.TOOL_FAILED, toolName, args, null, 0L, warn);
      history.add(new Turn("tool", "ERROR: " + warn));
      return toolCallCount + 1;
    }

    Map<String, Object> argMap = MAPPER.convertValue(args, Map.class);
    McpAgentClient.ToolCallOutcome outcome = mcp.callTool(toolName, argMap);
    persistToolCall(runId, toolName, args, outcome.result(),
        outcome.ok() ? "OK" : "ERROR", outcome.durationMs(), outcome.errorMessage());
    publishToolEvent(runId, outcome.ok() ? SceneEventType.TOOL_COMPLETED : SceneEventType.TOOL_FAILED,
        toolName, args, outcome.result(), outcome.durationMs(), outcome.errorMessage());
    if (outcome.ok()) {
      history.add(new Turn("tool", toolName + " OK: " + truncate(
          outcome.result() == null ? "{}" : outcome.result().toString(), HISTORY_TOOL_RESULT_CHARS)));
    } else {
      failedKeys.add(key);
      history.add(new Turn("tool", toolName + " ERROR [" + outcome.errorCode() + "]: "
          + outcome.errorMessage()));
      if ("STALE_REVISION".equals(outcome.errorCode()) && toolCallCount + 1 < props.getMaxToolCalls()
          && Instant.now().isBefore(deadline) && !isCancelled(runId)) {
        publishToolEvent(runId, SceneEventType.TOOL_STARTED, "get_scene_context",
            sceneContextArgs(sceneId), null, 0L, null);
        McpAgentClient.ToolCallOutcome reread = mcp.callTool("get_scene_context",
            Map.of("sceneId", sceneId.toString()));
        persistToolCall(runId, "get_scene_context", sceneContextArgs(sceneId),
            reread.result(), reread.ok() ? "OK" : "ERROR", reread.durationMs(), reread.errorMessage());
        publishToolEvent(runId, reread.ok() ? SceneEventType.TOOL_COMPLETED : SceneEventType.TOOL_FAILED,
            "get_scene_context", sceneContextArgs(sceneId), reread.result(),
            reread.durationMs(), reread.errorMessage());
        if (reread.ok()) {
          history.add(new Turn("tool", "get_scene_context (re-read after STALE_REVISION): "
              + truncate(reread.result().toString(), HISTORY_TOOL_RESULT_CHARS)));
        }
        return toolCallCount + 2;
      }
    }
    return toolCallCount + 1;
  }

  // ---- validation phase ----

  private record ValidationOutcome(boolean valid, boolean failed, String error,
                                   JsonNode result, int toolCallCount) {}

  /**
   * One orchestrator-driven {@code validate_layout} round (status
   * VALIDATING while it runs). Returns whether the layout is valid, failed
   * outright (tool error), or invalid with the result for correction.
   */
  private ValidationOutcome validateNow(UUID runId, UUID sceneId, McpAgentClient mcp, int toolCallCount) {
    setStatus(runId, AgentRunStatus.VALIDATING);
    publishToolEvent(runId, SceneEventType.TOOL_STARTED, "validate_layout",
        sceneContextArgs(sceneId), null, 0L, null);
    McpAgentClient.ToolCallOutcome outcome = mcp.callTool("validate_layout",
        Map.of("sceneId", sceneId.toString()));
    persistToolCall(runId, "validate_layout", sceneContextArgs(sceneId),
        outcome.result(), outcome.ok() ? "OK" : "ERROR", outcome.durationMs(), outcome.errorMessage());
    publishToolEvent(runId, outcome.ok() ? SceneEventType.TOOL_COMPLETED : SceneEventType.TOOL_FAILED,
        "validate_layout", sceneContextArgs(sceneId), outcome.result(),
        outcome.durationMs(), outcome.errorMessage());
    int count = toolCallCount + 1;
    if (!outcome.ok()) {
      return new ValidationOutcome(false, true,
          "Layout validation failed: " + outcome.errorMessage(), outcome.result(), count);
    }
    String status = outcome.result().path("status").asText("");
    if ("VALID".equals(status)) {
      return new ValidationOutcome(true, false, null, outcome.result(), count);
    }
    return new ValidationOutcome(false, false, null, outcome.result(), count);
  }

  // ---- run persistence helpers ----

  private void persistToolCall(UUID runId, String toolName, JsonNode args, JsonNode result,
                               String status, long durationMs, String error) {
    AgentToolCall row = new AgentToolCall();
    row.setAgentRunId(runId);
    row.setToolName(toolName);
    row.setArguments(toJson(args));
    row.setResult(result == null ? null : toJson(result));
    row.setStatus(status);
    row.setDurationMs(durationMs);
    row.setError(error);
    try {
      toolCalls.save(row);
    } catch (Exception e) {
      // The run row is gone (its project/scene was deleted mid-run, which
      // cascades to agent_runs) — the FK insert fails. Abort the run
      // quietly instead of failing loudly; there is nothing left to update.
      throw new RunGoneException("run " + runId + " no longer exists; tool-call row for '"
          + toolName + "' could not be persisted (" + rootMessage(e) + ")");
    }
    synchronized (lockFor(runId)) {
      runs.findById(runId).ifPresent(run -> {
        run.setToolCallCount((int) toolCalls.countByAgentRunId(runId));
        run.touch();
        runs.save(run);
      });
    }
  }

  private void setStatus(UUID runId, AgentRunStatus status) {
    synchronized (lockFor(runId)) {
      runs.findById(runId).ifPresent(run -> {
        if (run.getStatus().isTerminal()) return;
        run.setStatus(status);
        run.touch();
        runs.save(run);
      });
    }
  }

  /** Terminal transition: never overwrites a CANCELLED (or other terminal) status. */
  private void finishRun(UUID runId, AgentRunStatus outcome, String summary, String error, int toolCallCount) {
    AgentRun finished;
    synchronized (lockFor(runId)) {
      AgentRun run = runs.findById(runId).orElse(null);
      if (run == null || run.getStatus().isTerminal()) return;
      run.setStatus(outcome);
      run.setSummary(summary);
      run.setError(error);
      run.setFinishedAt(Instant.now());
      run.setDurationMs(durationMs(run));
      run.setToolCallCount((int) toolCalls.countByAgentRunId(runId));
      run.touch();
      finished = runs.save(run);
    }
    // The terminal event is emitted only for a transition this call made,
    // so a run cancelled from the request thread is never announced twice.
    SceneEventType type = switch (outcome) {
      case COMPLETED, PARTIALLY_COMPLETED -> SceneEventType.AGENT_COMPLETED;
      case FAILED -> SceneEventType.AGENT_FAILED;
      case CANCELLED -> SceneEventType.AGENT_CANCELLED;
      default -> null;
    };
    if (type != null) {
      publishAgentEvent(type, finished, terminalPayload(finished, summary, error));
    }
  }

  // ---- realtime events ----

  /**
   * Publishes an agent-lifecycle event for a run. The envelope revision is
   * the scene's current revision (0 when the scene is gone). A missing run
   * row (deleted mid-run) means there is nothing to announce — skip.
   */
  private void publishAgentEvent(SceneEventType type, AgentRun run, JsonNode payload) {
    if (run == null) return;
    events.publish(SceneEvent.create(type, run.getProjectId(), run.getSceneId(),
        run.getId(), null, sceneRevision(run.getSceneId()), payload));
  }

  /**
   * Publishes a tool-call event for the run's persisted outcome. The
   * payload carries the real arguments/result/error/duration — nothing is
   * simulated. A missing run row means the run was deleted mid-run; skip.
   */
  private void publishToolEvent(UUID runId, SceneEventType type, String toolName,
                                JsonNode args, JsonNode result, long durationMs, String error) {
    AgentRun run = runs.findById(runId).orElse(null);
    if (run == null) return;
    ObjectNode payload = SceneEvent.newPayload();
    payload.put("toolName", toolName == null ? "" : toolName);
    payload.set("arguments", args == null ? MAPPER.createObjectNode() : args);
    if (result != null) payload.set("result", result);
    payload.put("durationMs", durationMs);
    if (error != null) payload.put("error", error);
    events.publish(SceneEvent.create(type, run.getProjectId(), run.getSceneId(),
        run.getId(), null, sceneRevision(run.getSceneId()), payload));
  }

  /** Payload shared by the terminal agent events (status/summary/error/duration/tool calls). */
  private ObjectNode terminalPayload(AgentRun run, String summary, String error) {
    ObjectNode payload = SceneEvent.newPayload();
    payload.put("status", run.getStatus().name());
    if (summary != null) payload.put("summary", summary);
    if (error != null) payload.put("error", error);
    if (run.getDurationMs() != null) payload.put("durationMs", run.getDurationMs());
    payload.put("toolCallCount", run.getToolCallCount());
    return payload;
  }

  /** Current scene revision, or 0 when the scene cannot be read. */
  private int sceneRevision(UUID sceneId) {
    if (sceneId == null) return 0;
    try {
      return sceneRepo.findById(sceneId).map(Scene::getRevision).orElse(0);
    } catch (Exception e) {
      return 0;
    }
  }

  // ---- small helpers ----

  private Object lockFor(UUID runId) {
    return runLocks.computeIfAbsent(runId, k -> new Object());
  }

  private Object lockForScene(UUID sceneId) {
    return sceneLocks.computeIfAbsent(sceneId, k -> new Object());
  }

  private boolean isCancelled(UUID runId) {
    AtomicBoolean flag = cancelFlags.get(runId);
    if (flag != null && flag.get()) return true;
    return runs.findById(runId).map(r -> r.getStatus() == AgentRunStatus.CANCELLED).orElse(false);
  }

  /** True once the run row itself is gone (its project/scene was deleted mid-run). */
  private boolean isRunGone(UUID runId) {
    return !runs.existsById(runId);
  }

  /** Thrown when the run row disappears mid-run; the loop aborts quietly (see executeRun). */
  private static class RunGoneException extends RuntimeException {
    RunGoneException(String message) { super(message); }
  }

  /** Thrown when the pre-run Ollama probe fails; the run ends FAILED before any checkpoint. */
  private static class OllamaPrecheckException extends RuntimeException {
    OllamaPrecheckException(String message) { super(message); }
  }

  private static long durationMs(AgentRun run) {
    Instant start = run.getStartedAt() != null ? run.getStartedAt() : run.getCreatedAt();
    Instant end = run.getFinishedAt() != null ? run.getFinishedAt() : Instant.now();
    return Duration.between(start, end).toMillis();
  }

  private static String composeSummary(String modelSummary, int toolCallCount, String validationNote) {
    String base = modelSummary == null || modelSummary.isBlank()
        ? "Agent run finished after " + toolCallCount + " tool call(s)."
        : modelSummary.strip();
    return base + " " + validationNote;
  }

  private static String issuesText(JsonNode validation) {
    if (validation == null) return "unknown issues";
    List<String> parts = new ArrayList<>();
    for (JsonNode issue : validation.path("issues")) {
      parts.add(issue.path("type").asText() + ": " + issue.path("message").asText());
    }
    return parts.isEmpty() ? "validation status " + validation.path("status").asText()
        : String.join("; ", parts);
  }

  private static JsonNode sceneContextArgs(UUID sceneId) {
    return MAPPER.createObjectNode().put("sceneId", sceneId.toString());
  }

  private static String toJson(JsonNode node) {
    try {
      return node == null ? null : MAPPER.writeValueAsString(node);
    } catch (Exception e) {
      return node == null ? null : node.toString();
    }
  }

  private static String truncate(String text, int maxChars) {
    if (text == null) return "";
    return text.length() <= maxChars ? text : text.substring(0, maxChars) + "… [truncated]";
  }

  private static String rootMessage(Exception e) {
    Throwable t = e;
    while (t.getCause() != null) t = t.getCause();
    return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
  }
}

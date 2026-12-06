package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.List;
import java.util.UUID;

/**
 * The model's side of the agent loop, behind an interface so the
 * orchestrator can be tested without Ollama (tests inject a stub that
 * emits scripted decisions). The production implementation
 * ({@link OllamaAgentLlmClient}) asks Ollama for one structured decision
 * per turn; it never executes tools itself — the orchestrator validates
 * and executes every decision through the genuine MCP client.
 *
 * <p>Only two decisions exist, so there is no room for the model to smuggle
 * in free-form instructions: either call one discovered tool with JSON
 * arguments, or finish with a summary. Raw model reasoning is never
 * persisted — only the decision, the tool calls and their results.
 */
public interface AgentLlmClient {

  /** One turn of history: an assistant decision or a tool result fed back to the model. */
  record Turn(String role, String content) {}

  /** Everything the model needs for one decision. */
  record LlmRequest(UUID sceneId, String systemPrompt, String userPrompt,
                    List<McpAgentClient.DiscoveredTool> tools, List<Turn> history) {}

  /** The model's decision for this turn. */
  sealed interface Decision permits Decision.CallTool, Decision.Done {
    /** Call one discovered tool with these (not yet validated) arguments. */
    record CallTool(String toolName, JsonNode arguments) implements Decision {}
    /** Stop: the run is done, with this summary for the user. */
    record Done(String summary) implements Decision {}
  }

  /** Thrown when the model cannot be reached at all (Ollama down). */
  class LlmUnavailableException extends RuntimeException {
    public LlmUnavailableException(String message) { super(message); }
    public LlmUnavailableException(String message, Throwable cause) { super(message, cause); }
  }

  /**
   * Lightweight pre-flight probe of the model backend, run before a run
   * writes its pre-run checkpoint: empty when the model looks reachable,
   * otherwise the "Ollama is unavailable" error the run should fail with
   * (no checkpoint written, no revision bumped). The default assumes
   * reachable, so test stubs that script {@link #nextTurn} failures keep
   * working — they model the residual case where the backend answers the
   * probe but the model call itself fails, in which case the checkpoint
   * was already written. The production implementation
   * ({@link OllamaAgentLlmClient}) does a short-timeout GET of Ollama's
   * {@code /api/tags}.
   */
  default java.util.Optional<String> reachabilityError() {
    return java.util.Optional.empty();
  }

  /** Asks the model for its next decision. Throws {@link LlmUnavailableException} if the model is unreachable. */
  Decision nextTurn(LlmRequest request);
}

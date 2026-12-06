package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Optional;

/**
 * The production {@link AgentLlmClient}: one structured decision per turn
 * from Ollama (Spring AI {@code OllamaChatModel}).
 *
 * <p>Why the structured-fallback envelope instead of native Spring AI tool
 * calling: the envelope keeps every model decision inspectable before
 * anything executes — the orchestrator validates the tool name and the
 * arguments against the <em>discovered</em> MCP schemas, records the
 * attempt, and only then calls the tool. Native tool calling would let
 * the framework execute calls the orchestrator never saw, which would
 * defeat the validation, de-duplication and persistence the run contract
 * requires. The model is given the discovered schemas in the prompt, so
 * it only ever proposes tools the server actually serves.
 *
 * <p>Ollama is absent in the build VM, so this class fails soft exactly
 * like {@link AgentService}: any model failure becomes an
 * {@link AgentLlmClient.LlmUnavailableException} whose message starts
 * with "Ollama is unavailable", and the run ends FAILED with that error.
 */
@Service
public class OllamaAgentLlmClient implements AgentLlmClient {
  private static final Logger log = LoggerFactory.getLogger(OllamaAgentLlmClient.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final ChatClient chatClient;
  private final String model;
  private final String baseUrl;

  public OllamaAgentLlmClient(OllamaChatModel chatModel,
                              @Value("${spring.ai.ollama.chat.model:qwen2.5:7b}") String model,
                              @Value("${spring.ai.ollama.base-url:http://localhost:11434}") String baseUrl) {
    this.chatClient = ChatClient.builder(chatModel).build();
    this.model = model;
    this.baseUrl = baseUrl;
  }

  /**
   * Probes Ollama with a short-timeout GET of {@code /api/tags}: any 2xx
   * means the server is up (the model itself may still be missing — that
   * failure surfaces on the first model call, after the checkpoint).
   * Anything else — connection refused, timeout, non-2xx — returns the
   * same "Ollama is unavailable" error {@link #nextTurn} produces, so the
   * orchestrator can fail the run before writing the pre-run checkpoint.
   */
  @Override
  public Optional<String> reachabilityError() {
    String url = baseUrl.endsWith("/") ? baseUrl + "api/tags" : baseUrl + "/api/tags";
    try {
      HttpClient client = HttpClient.newBuilder()
          .connectTimeout(Duration.ofSeconds(2))
          .build();
      HttpRequest request = HttpRequest.newBuilder(URI.create(url))
          .timeout(Duration.ofSeconds(3))
          .GET()
          .build();
      HttpResponse<Void> response = client.send(request, HttpResponse.BodyHandlers.discarding());
      if (response.statusCode() >= 200 && response.statusCode() < 300) return Optional.empty();
      return Optional.of(unavailableMessage("GET " + url + " returned HTTP " + response.statusCode()));
    } catch (Exception e) {
      return Optional.of(unavailableMessage(rootMessage(e)));
    }
  }

  /** The shared "Ollama is unavailable" wording (same family as the chat 503). */
  private String unavailableMessage(String cause) {
    return "Ollama is unavailable (model " + model + ", base URL from OLLAMA_BASE_URL). "
        + "Install Ollama on the host and pull the model; see README. Cause: " + cause;
  }

  @Override
  public Decision nextTurn(LlmRequest request) {
    String prompt = renderPrompt(request);
    String content;
    try {
      content = chatClient.prompt()
          .system(request.systemPrompt())
          .user(prompt)
          .call()
          .content();
    } catch (Exception e) {
      throw new LlmUnavailableException(unavailableMessage(rootMessage(e)), e);
    }
    if (content == null || content.isBlank()) {
      log.warn("ollama agent: empty reply; treating as done with no summary");
      return new Decision.Done("");
    }
    return parseDecision(content);
  }

  /**
   * Renders one turn: the user request, the discovered tools with their
   * JSON schemas, and the conversation so far (past decisions and tool
   * results only — never raw reasoning). The model must answer with
   * exactly one JSON object: a CALL_TOOL decision or a DONE decision.
   */
  private String renderPrompt(LlmRequest request) {
    StringBuilder sb = new StringBuilder();
    sb.append("Scene id: ").append(request.sceneId()).append("\n");
    sb.append("User request: ").append(request.userPrompt()).append("\n\n");
    sb.append("Available tools (discovered from the live MCP server — use ONLY these tool names):\n");
    for (McpAgentClient.DiscoveredTool tool : request.tools()) {
      sb.append("- ").append(tool.name()).append(": ").append(tool.description()).append("\n");
      sb.append("  inputSchema: ").append(tool.inputSchema().toString()).append("\n");
    }
    if (!request.history().isEmpty()) {
      sb.append("\nConversation so far:\n");
      for (Turn turn : request.history()) {
        sb.append("[").append(turn.role()).append("] ").append(turn.content()).append("\n");
      }
    }
    sb.append("""
        \nReply with exactly one JSON object and no other text:
        {"action":"CALL_TOOL","toolName":"<one of the tools above>","arguments":{...}} to call a tool, or
        {"action":"DONE","summary":"<concise summary of what changed>"} when the request is complete.
        """);
    return sb.toString();
  }

  /** Parses the model's reply. A reply with no JSON envelope is treated as a DONE summary (prose answer). */
  private Decision parseDecision(String content) {
    int start = content.indexOf('{');
    int end = content.lastIndexOf('}');
    if (start < 0 || end <= start) {
      log.warn("ollama agent: reply contained no JSON object; treating prose as the final summary");
      return new Decision.Done(content.strip());
    }
    JsonNode node;
    try {
      node = MAPPER.readTree(content.substring(start, end + 1));
    } catch (Exception e) {
      log.warn("ollama agent: reply JSON unparseable; treating prose as the final summary");
      return new Decision.Done(content.strip());
    }
    String action = node.path("action").asText("");
    if ("CALL_TOOL".equalsIgnoreCase(action)) {
      String toolName = node.path("toolName").asText("");
      JsonNode args = node.path("arguments");
      if (!args.isObject()) args = MAPPER.createObjectNode();
      return new Decision.CallTool(toolName, args);
    }
    if ("DONE".equalsIgnoreCase(action)) {
      return new Decision.Done(node.path("summary").asText(""));
    }
    log.warn("ollama agent: unknown action '{}'; treating reply as the final summary", action);
    return new Decision.Done(content.strip());
  }

  private static String rootMessage(Exception e) {
    Throwable t = e;
    while (t.getCause() != null) t = t.getCause();
    return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
  }
}

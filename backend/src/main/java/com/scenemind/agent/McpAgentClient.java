package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.util.List;
import java.util.Map;

/**
 * The agent's genuine MCP client: a real {@link McpSyncClient} over
 * Streamable HTTP to the backend's own {@code /mcp} endpoint, authenticated
 * with the calling user's JWT as the Bearer token. One client per run,
 * closed when the run ends.
 *
 * <p>Every scene mutation the agent performs goes through
 * {@link #callTool(String, Map)} — the agent NEVER calls
 * {@code SceneDomainService} or {@code SceneMcpTools} directly, so the
 * revision guard, ownership checks and spatial validation apply to agent
 * edits exactly as they do to human edits.
 *
 * <p>Tool results are JSON text (Spring AI 1.0.x does not populate
 * {@code structuredContent}, so the text JSON is parsed here). Failures
 * are returned as structured {@link ToolCallOutcome}s — {@code isError}
 * results and transport failures/timeouts never throw out of the client,
 * so the orchestrator can record them and decide what to do next.
 */
public class McpAgentClient implements AutoCloseable {
  private static final Logger log = LoggerFactory.getLogger(McpAgentClient.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** A tool as discovered from the live server (name, description, JSON input schema). */
  public record DiscoveredTool(String name, String description, JsonNode inputSchema) {}

  /** The outcome of one tool call: parsed JSON on success, error details on failure. */
  public record ToolCallOutcome(boolean ok, JsonNode result, String errorCode, String errorMessage,
                                long durationMs) {}

  private final McpSyncClient client;

  private McpAgentClient(McpSyncClient client) {
    this.client = client;
  }

  /** Connects and initializes a per-run client against {@code {baseUrl}/mcp}. */
  public static McpAgentClient connect(String baseUrl, String jwtToken) {
    var builder = HttpClientStreamableHttpTransport.builder(baseUrl).endpoint("/mcp");
    builder.httpRequestCustomizer((req, method, uri, body) ->
        req.header("Authorization", "Bearer " + jwtToken));
    McpSyncClient client = McpClient.sync(builder.build())
        .requestTimeout(Duration.ofSeconds(30))
        .clientInfo(new McpSchema.Implementation("scenemind-agent-run", "0.1.0"))
        .build();
    client.initialize();
    return new McpAgentClient(client);
  }

  /** Discovers the tools the server currently serves (name + description + input schema). */
  public List<DiscoveredTool> listTools() {
    return client.listTools().tools().stream()
        .map(t -> new DiscoveredTool(t.name(), t.description(),
            t.inputSchema() == null ? MAPPER.createObjectNode() : MAPPER.valueToTree(t.inputSchema())))
        .toList();
  }

  /**
   * Calls one tool over the MCP protocol. Never throws for a tool-level or
   * transport failure: those come back as an {@link ToolCallOutcome} with
   * {@code ok=false} so the run can record and recover from them.
   */
  public ToolCallOutcome callTool(String toolName, Map<String, Object> args) {
    long start = System.nanoTime();
    try {
      McpSchema.CallToolResult result =
          client.callTool(new McpSchema.CallToolRequest(toolName, args));
      long durationMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
      if (result.content().isEmpty() || !(result.content().get(0) instanceof McpSchema.TextContent text)) {
        return new ToolCallOutcome(false, null, "EMPTY_RESULT",
            "Tool " + toolName + " returned no text content", durationMs);
      }
      JsonNode parsed = parseJson(text.text());
      if (Boolean.TRUE.equals(result.isError())) {
        JsonNode err = parsed.path("error");
        String code = err.path("code").asText("TOOL_ERROR");
        String message = err.path("message").asText(text.text());
        if (err.has("currentRevision")) {
          message += " (currentRevision=" + err.path("currentRevision").asInt() + ")";
        }
        log.warn("mcp agent tool={} isError code={} message={}", toolName, code, message);
        return new ToolCallOutcome(false, parsed, code, message, durationMs);
      }
      return new ToolCallOutcome(true, parsed, null, null, durationMs);
    } catch (Exception e) {
      long durationMs = Duration.ofNanos(System.nanoTime() - start).toMillis();
      String message = "MCP call to " + toolName + " failed: " + rootMessage(e);
      log.warn("mcp agent tool={} transport failure: {}", toolName, message);
      return new ToolCallOutcome(false, null, "TRANSPORT_ERROR", message, durationMs);
    }
  }

  private static JsonNode parseJson(String text) {
    try {
      return MAPPER.readTree(text);
    } catch (Exception e) {
      ObjectNode fallback = MAPPER.createObjectNode();
      fallback.put("text", text);
      return fallback;
    }
  }

  private static String rootMessage(Exception e) {
    Throwable t = e;
    while (t.getCause() != null) t = t.getCause();
    return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
  }

  @Override
  public void close() {
    try {
      client.close();
    } catch (Exception e) {
      log.warn("mcp agent client close failed: {}", e.getMessage());
    }
  }
}

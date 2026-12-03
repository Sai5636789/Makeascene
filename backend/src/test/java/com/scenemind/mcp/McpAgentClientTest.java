package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenemind.agent.McpAgentClient;
import com.scenemind.auth.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.util.List;
import java.util.Map;
import java.util.UUID;

import static com.scenemind.mcp.McpTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;

/**
 * The agent's genuine MCP client against the real server over the real
 * protocol: discover the 9 tools, drive get_scene_context → search_assets
 * → add_object → validate_layout → save_scene through the client, and
 * confirm the persisted scene via REST GET. A stale-revision call comes
 * back as a structured failure outcome, never an exception.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class McpAgentClientTest {
  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @LocalServerPort int port;

  private Ctx ctx;

  @AfterEach
  void teardown() throws Exception {
    if (ctx != null) {
      try { deleteProject(mvc, ctx); } catch (Exception ignored) { /* already gone */ }
      users.deleteById(UUID.fromString(ctx.userId()));
    }
  }

  @Test
  void discoversNineToolsAndDrivesSceneEdits() throws Exception {
    ctx = setupScene(mvc, "agentmcp");
    try (McpAgentClient client = McpAgentClient.connect("http://[::1]:" + port, ctx.token())) {
      List<String> names = client.listTools().stream()
          .map(McpAgentClient.DiscoveredTool::name).sorted().toList();
      assertEquals(List.of(EXPECTED_TOOLS), names, "agent client must discover exactly the 9 tools");
      assertTrue(client.listTools().stream()
          .allMatch(t -> t.inputSchema() != null && t.inputSchema().has("properties")));

      JsonNode context = callOk(client, "get_scene_context", Map.of("sceneId", ctx.sceneId()));
      assertEquals(0, context.path("revision").asInt());

      JsonNode search = callOk(client, "search_assets", Map.of("query", "sofa"));
      assertTrue(search.path("totalMatches").asInt() >= 1);

      JsonNode added = callOk(client, "add_object", Map.of(
          "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa",
          "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 0));
      assertEquals(1, added.path("revision").asInt());
      assertFalse(added.path("objectId").asText().isBlank());

      JsonNode validation = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
      assertEquals("VALID", validation.path("status").asText());

      JsonNode saved = callOk(client, "save_scene", Map.of(
          "sceneId", ctx.sceneId(), "description", "Agent client check", "expectedRevision", 1));
      assertEquals(2, saved.path("revision").asInt());

      // Stale revision is a structured failure outcome, not an exception.
      McpAgentClient.ToolCallOutcome stale = client.callTool("add_object", Map.of(
          "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa Two",
          "position", List.of(1.0, 0.425, 0.0), "expectedRevision", 0));
      assertFalse(stale.ok());
      assertEquals("STALE_REVISION", stale.errorCode());
      assertTrue(stale.errorMessage().contains("currentRevision=2"), stale.errorMessage());
    }

    JsonNode scene = getScene(mvc, ctx);
    assertEquals(2, scene.path("revision").asInt());
    assertEquals(1, scene.path("state").path("objects").size());
    assertEquals("sofa", scene.path("state").path("objects").get(0).path("assetId").asText());
  }

  /** Same helpers as McpTestSupport.callOk, but over the agent client. */
  private static JsonNode callOk(McpAgentClient client, String tool, Map<String, Object> args) {
    McpAgentClient.ToolCallOutcome outcome = client.callTool(tool, args);
    assertTrue(outcome.ok(), tool + " failed: " + outcome.errorMessage());
    return outcome.result();
  }
}

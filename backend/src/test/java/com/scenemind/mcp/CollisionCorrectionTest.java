package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenemind.auth.UserRepository;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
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
 * Collision-correction scenario through the real MCP client over Streamable
 * HTTP (no model involved): two sofas at the same spot collide, the
 * validator suggests a free position, moving the second sofa there
 * revalidates to VALID. Regression test for the Day 3 agent correction
 * loop — the orchestrator relies on exactly this suggest → move →
 * revalidate round-trip.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class CollisionCorrectionTest {
  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @LocalServerPort int port;

  private Ctx ctx;
  private McpSyncClient client;

  @BeforeEach
  void setup() throws Exception {
    ctx = setupScene(mvc, "collision");
    client = connect(port, ctx.token());
  }

  @AfterEach
  void teardown() throws Exception {
    if (client != null) client.close();
    if (ctx != null) {
      try { deleteProject(mvc, ctx); } catch (Exception ignored) { /* already gone */ }
      users.deleteById(UUID.fromString(ctx.userId()));
    }
  }

  @Test
  void twoSofasCollideThenSuggestedMoveRevalidates() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    System.out.println("[collision] room created, revision 1");

    JsonNode sofaOne = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa One",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 1));
    String sofaOneId = sofaOne.path("objectId").asText();
    JsonNode sofaTwo = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa Two",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 2));
    String sofaTwoId = sofaTwo.path("objectId").asText();
    System.out.println("[collision] Sofa One at [0.0, 0.425, 0.0], Sofa Two at [0.0, 0.425, 0.0], revision 3");

    JsonNode invalid = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
    assertEquals("INVALID", invalid.path("status").asText());
    assertEquals(1, invalid.path("collisionPairs").size());
    JsonNode collision = null;
    for (JsonNode issue : invalid.path("issues")) {
      if ("COLLISION".equals(issue.path("type").asText())) collision = issue;
    }
    assertNotNull(collision, "expected a COLLISION issue: " + invalid);
    assertTrue(collision.path("objectIds").toString().contains(sofaOneId));
    assertTrue(collision.path("objectIds").toString().contains(sofaTwoId));
    System.out.println("[collision] validate -> INVALID, issue: " + collision.path("message").asText());

    JsonNode suggestion = null;
    for (JsonNode s : invalid.path("suggestions")) {
      if (sofaTwoId.equals(s.path("objectId").asText())) suggestion = s;
    }
    assertNotNull(suggestion, "expected a suggestion for Sofa Two: " + invalid);
    assertFalse(suggestion.path("suggestedPosition").isNull(),
        "validator must suggest a free position for Sofa Two");
    List<Double> suggested = List.of(
        suggestion.path("suggestedPosition").get(0).asDouble(),
        suggestion.path("suggestedPosition").get(1).asDouble(),
        suggestion.path("suggestedPosition").get(2).asDouble());
    System.out.println("[collision] suggestion for Sofa Two: " + suggested
        + " (" + suggestion.path("reason").asText() + ")");

    JsonNode moved = callOk(client, "update_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", sofaTwoId,
        "position", suggested, "expectedRevision", 3));
    assertEquals(4, moved.path("revision").asInt());
    System.out.println("[collision] Sofa Two moved to " + suggested + ", revision 4");

    JsonNode valid = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
    assertEquals("VALID", valid.path("status").asText());
    assertTrue(valid.path("issues").isEmpty(), "expected no issues after the move: " + valid);
    System.out.println("[collision] revalidate -> VALID");

    JsonNode scene = getScene(mvc, ctx);
    assertEquals(4, scene.path("revision").asInt());
    JsonNode objects = scene.path("state").path("objects");
    assertEquals(7, objects.size(), "floor + 4 walls + 2 sofas");
    for (JsonNode obj : objects) {
      if (sofaTwoId.equals(obj.path("id").asText())) {
        assertEquals(suggested.get(0), obj.path("position").get(0).asDouble(), 1e-9);
        assertEquals(suggested.get(2), obj.path("position").get(2).asDouble(), 1e-9);
      }
    }
  }
}

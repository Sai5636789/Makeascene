package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenemind.auth.UserRepository;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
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
 * Happy path, stale-revision and invalid-argument coverage for all 9 MCP
 * tools, exercised through a real MCP client over Streamable HTTP against
 * the real server — never through direct Java calls to the tools.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class McpServerToolsTest {
  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @LocalServerPort int port;

  private Ctx ctx;
  private McpSyncClient client;

  @BeforeEach
  void setup() throws Exception {
    ctx = setupScene(mvc, "mcptools");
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
  void getSceneContextOnEmptyScene() throws Exception {
    JsonNode out = callOk(client, "get_scene_context", Map.of("sceneId", ctx.sceneId()));
    assertEquals(ctx.sceneId(), out.path("sceneId").asText());
    assertEquals(0, out.path("revision").asInt());
    assertEquals(0, out.path("objectCount").asInt());
    assertTrue(out.path("room").path("width").isNull(), "no room built yet");
    assertEquals("meters", out.path("units").asText());
  }

  @Test
  void createRoomHappyPathAndStaleRevision() throws Exception {
    JsonNode out = callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    assertEquals(1, out.path("revision").asInt());
    assertEquals(5, out.path("objectIds").size(), "floor + 4 walls, no ceiling");
    assertEquals(6.0, out.path("room").path("width").asDouble());

    JsonNode context = callOk(client, "get_scene_context", Map.of("sceneId", ctx.sceneId()));
    assertEquals(6.0, context.path("room").path("width").asDouble());
    assertEquals(3.0, context.path("room").path("height").asDouble());

    // Stale revision: replaying rev 0 now fails with the structured 409.
    McpSchema.CallToolResult stale = callRaw(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode error = assertToolError(stale, "STALE_REVISION");
    assertEquals(1, error.path("currentRevision").asInt());
  }

  @Test
  void createRoomInvalidArguments() throws Exception {
    McpSchema.CallToolResult bad = callRaw(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", -6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    assertToolError(bad, "INVALID_ARGUMENT");

    McpSchema.CallToolResult missingRev = callRaw(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2));
    assertTrue(Boolean.TRUE.equals(missingRev.isError()),
        "expectedRevision is required by the tool schema, got: " + textOf(missingRev));
  }

  @Test
  void searchAssetsFindsSofa() throws Exception {
    JsonNode out = callOk(client, "search_assets", Map.of("query", "sofa"));
    assertTrue(out.path("totalMatches").asInt() >= 1);
    boolean found = false;
    for (JsonNode a : out.path("assets")) {
      if ("sofa".equals(a.path("id").asText())) {
        found = true;
        assertEquals(2.0, a.path("dimensions").path("width").asDouble());
        assertEquals("Living", a.path("category").asText());
      }
    }
    assertTrue(found, "sofa must be in the catalog results: " + out);

    JsonNode living = callOk(client, "search_assets",
        Map.of("category", "Living", "maximumResults", 50));
    assertTrue(living.path("count").asInt() >= 1);
    for (JsonNode a : living.path("assets")) assertEquals("Living", a.path("category").asText());

    McpSchema.CallToolResult bad = callRaw(client, "search_assets", Map.of("maximumResults", 0));
    assertToolError(bad, "INVALID_ARGUMENT");
  }

  @Test
  void addObjectAssetAndGeometry() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode sofa = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 1));
    assertEquals(2, sofa.path("revision").asInt());
    assertFalse(sofa.path("objectId").asText().isBlank());
    assertEquals(2.0, sofa.path("dimensions").path("width").asDouble());
    assertEquals(0.425, sofa.path("appliedTransformation").path("position").get(1).asDouble());

    JsonNode box = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "geometryType", "box", "name", "Crate",
        "position", List.of(2.0, 0.5, 1.0),
        "dimensions", Map.of("width", 1.0, "height", 1.0, "depth", 1.0),
        "expectedRevision", 2));
    assertEquals(3, box.path("revision").asInt());
    assertEquals("box", box.path("object").path("type").asText());
  }

  @Test
  void addObjectInvalidArguments() throws Exception {
    // Both assetId and geometryType.
    assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "geometryType", "box", "name", "X",
        "position", List.of(0.0, 0.0, 0.0), "expectedRevision", 0)), "INVALID_ARGUMENT");
    // Neither.
    assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "name", "X",
        "position", List.of(0.0, 0.0, 0.0), "expectedRevision", 0)), "INVALID_ARGUMENT");
    // Unknown asset.
    assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "no-such-asset", "name", "X",
        "position", List.of(0.0, 0.0, 0.0), "expectedRevision", 0)), "INVALID_ARGUMENT");
    // Geometry without dimensions.
    assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "geometryType", "box", "name", "X",
        "position", List.of(0.0, 0.0, 0.0), "expectedRevision", 0)), "INVALID_ARGUMENT");
    // Bad position shape.
    assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "X",
        "position", List.of(0.0, 0.0), "expectedRevision", 0)), "INVALID_ARGUMENT");
  }

  @Test
  void addObjectStaleRevision() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode error = assertToolError(callRaw(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 0)), "STALE_REVISION");
    assertEquals(1, error.path("currentRevision").asInt());
  }

  @Test
  void updateObjectPreservesUnspecifiedProperties() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode added = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa",
        "position", List.of(0.0, 0.425, 0.0), "material", "#336699", "expectedRevision", 1));
    String objectId = added.path("objectId").asText();

    JsonNode updated = callOk(client, "update_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", objectId,
        "position", List.of(1.0, 0.425, 1.0), "expectedRevision", 2));
    assertEquals(3, updated.path("revision").asInt());
    assertEquals(1.0, updated.path("object").path("position").get(0).asDouble());
    assertEquals("#336699", updated.path("object").path("material").path("color").asText(),
        "material must be preserved when not supplied");
    assertEquals("sofa", updated.path("object").path("assetId").asText());

    // No updatable field at all.
    assertToolError(callRaw(client, "update_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", objectId, "expectedRevision", 3)),
        "INVALID_ARGUMENT");
    // Stale revision.
    assertToolError(callRaw(client, "update_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", objectId,
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 2)), "STALE_REVISION");
  }

  @Test
  void removeObjectHappyPathAndErrors() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode added = callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 1));
    String objectId = added.path("objectId").asText();

    JsonNode removed = callOk(client, "remove_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", objectId, "expectedRevision", 2));
    assertEquals(3, removed.path("revision").asInt());
    assertEquals(objectId, removed.path("removedObjectId").asText());

    // Already removed: not found.
    assertToolError(callRaw(client, "remove_object", Map.of(
        "sceneId", ctx.sceneId(), "objectId", objectId, "expectedRevision", 3)), "NOT_FOUND");
  }

  @Test
  void validateLayoutDetectsCollision() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa One",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 1));
    JsonNode valid = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
    assertEquals("VALID", valid.path("status").asText());
    assertTrue(valid.path("schemaValid").asBoolean());

    callOk(client, "add_object", Map.of(
        "sceneId", ctx.sceneId(), "assetId", "sofa", "name", "Sofa Two",
        "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 2));
    JsonNode invalid = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
    assertEquals("INVALID", invalid.path("status").asText());
    assertEquals(1, invalid.path("collisionPairs").size());
    assertFalse(invalid.path("suggestions").isEmpty(), "a free position should be suggested");
  }

  @Test
  void saveSceneCheckpointsAndBumpsRevision() throws Exception {
    callOk(client, "create_room", Map.of(
        "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
        "wallThickness", 0.2, "expectedRevision", 0));
    JsonNode saved = callOk(client, "save_scene", Map.of(
        "sceneId", ctx.sceneId(), "description", "Room shell done", "expectedRevision", 1));
    assertFalse(saved.path("checkpointId").asText().isBlank());
    assertEquals(2, saved.path("revision").asInt());
    assertFalse(saved.path("createdAt").asText().isBlank());

    assertToolError(callRaw(client, "save_scene", Map.of(
        "sceneId", ctx.sceneId(), "description", "stale", "expectedRevision", 1)), "STALE_REVISION");
  }

  @Test
  void updateLightingHappyPathAndErrors() throws Exception {
    JsonNode warm = callOk(client, "update_lighting", Map.of(
        "sceneId", ctx.sceneId(),
        "lighting", Map.of(
            "ambient", Map.of("intensity", 0.9, "color", "#ffd9a0"),
            "directional", Map.of("intensity", 1.0, "color", "#fff2dd",
                "position", List.of(5.0, 8.0, 5.0), "castShadow", true)),
        "expectedRevision", 0));
    assertEquals(1, warm.path("revision").asInt());
    assertEquals(0.9, warm.path("lighting").path("ambient").path("intensity").asDouble());
    assertEquals("#ffd9a0", warm.path("lighting").path("ambient").path("color").asText());
    assertEquals("#fff2dd", warm.path("lighting").path("directional").path("color").asText());

    // Partial update: only ambient intensity changes; directional is preserved.
    JsonNode dimmer = callOk(client, "update_lighting", Map.of(
        "sceneId", ctx.sceneId(),
        "lighting", Map.of("ambient", Map.of("intensity", 0.4)),
        "expectedRevision", 1));
    assertEquals(2, dimmer.path("revision").asInt());
    assertEquals(0.4, dimmer.path("lighting").path("ambient").path("intensity").asDouble());
    assertEquals("#ffd9a0", dimmer.path("lighting").path("ambient").path("color").asText(),
        "ambient color must be preserved when not supplied");
    assertEquals("#fff2dd", dimmer.path("lighting").path("directional").path("color").asText());

    // Unknown lighting key, empty lighting, stale revision.
    assertToolError(callRaw(client, "update_lighting", Map.of(
        "sceneId", ctx.sceneId(),
        "lighting", Map.of("spot", Map.of("intensity", 1.0)),
        "expectedRevision", 2)), "INVALID_ARGUMENT");
    assertToolError(callRaw(client, "update_lighting", Map.of(
        "sceneId", ctx.sceneId(), "lighting", Map.of(),
        "expectedRevision", 2)), "INVALID_ARGUMENT");
    assertToolError(callRaw(client, "update_lighting", Map.of(
        "sceneId", ctx.sceneId(),
        "lighting", Map.of("ambient", Map.of("intensity", 0.5)),
        "expectedRevision", 1)), "STALE_REVISION");
  }

  @Test
  void crossOwnerSceneIsNotVisible() throws Exception {
    Ctx other = setupScene(mvc, "mcpother");
    try (McpSyncClient otherClient = connect(port, other.token())) {
      JsonNode error = assertToolError(callRaw(otherClient, "get_scene_context",
          Map.of("sceneId", ctx.sceneId())), "NOT_FOUND");
      assertTrue(error.path("message").asText().contains("not found")
          || error.path("message").asText().contains("Scene"), error.toString());
    } finally {
      deleteProject(mvc, other);
      users.deleteById(UUID.fromString(other.userId()));
    }
  }
}

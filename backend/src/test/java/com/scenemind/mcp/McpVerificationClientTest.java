package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.scenemind.auth.UserRepository;
import io.modelcontextprotocol.client.McpSyncClient;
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
 * Task 7 verification client: the exact 10-step sequence against the REAL
 * server over the REAL MCP protocol (Streamable HTTP), with assertions on
 * real tool results at every step — it fails if the protocol breaks.
 *
 * <p>Run it alone with:
 * <pre>cd backend && ./mvnw -Dtest=McpVerificationClientTest test</pre>
 * (JAVA_HOME=/home/hatch/.local/jdk21 in this VM.)
 *
 * <ol>
 *   <li>connect</li>
 *   <li>discover tools</li>
 *   <li>get_scene_context</li>
 *   <li>create_room</li>
 *   <li>search for a sofa</li>
 *   <li>add the sofa</li>
 *   <li>update the sofa position</li>
 *   <li>validate the layout</li>
 *   <li>save the scene</li>
 *   <li>retrieve the persisted result (GET the scene via REST and confirm
 *       the sofa, the room and the revision are there)</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class McpVerificationClientTest {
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
  void verificationSequenceEndToEnd() throws Exception {
    ctx = setupScene(mvc, "mcpverify");

    // (1) Connect over Streamable HTTP with the user's JWT.
    System.out.println("[1] connect: POST http://[::1]:" + port + "/mcp (Streamable HTTP, JWT auth)");
    McpSyncClient client = connect(port, ctx.token());
    try {
      assertTrue(client.isInitialized(), "client must be initialized after connect");
      System.out.println("[1] connected: server=" + client.getServerInfo().name()
          + " " + client.getServerInfo().version());

      // (2) Discover tools.
      List<String> tools = client.listTools().tools().stream()
          .map(t -> t.name()).sorted().toList();
      System.out.println("[2] discover tools: " + tools);
      assertEquals(List.of(EXPECTED_TOOLS), tools, "exactly the 8 scene tools");

      // (3) get_scene_context on the fresh scene.
      JsonNode context = callOk(client, "get_scene_context", Map.of("sceneId", ctx.sceneId()));
      System.out.println("[3] get_scene_context: revision=" + context.path("revision").asInt()
          + " objects=" + context.path("objectCount").asInt());
      assertEquals(0, context.path("revision").asInt());
      assertEquals(0, context.path("objectCount").asInt());

      // (4) create_room.
      JsonNode room = callOk(client, "create_room", Map.of(
          "sceneId", ctx.sceneId(), "width", 6.0, "depth", 5.0, "height", 3.0,
          "wallThickness", 0.2, "floorMaterial", "#9c8a70", "wallMaterial", "#e8e4dc",
          "expectedRevision", 0));
      System.out.println("[4] create_room: revision=" + room.path("revision").asInt()
          + " objectIds=" + room.path("objectIds").size());
      assertEquals(1, room.path("revision").asInt());
      assertEquals(5, room.path("objectIds").size());

      // (5) Search for a sofa.
      JsonNode search = callOk(client, "search_assets", Map.of("query", "sofa"));
      System.out.println("[5] search_assets 'sofa': totalMatches=" + search.path("totalMatches").asInt());
      assertTrue(search.path("totalMatches").asInt() >= 1);
      String sofaAssetId = null;
      for (JsonNode a : search.path("assets")) {
        if ("sofa".equals(a.path("id").asText())) sofaAssetId = a.path("id").asText();
      }
      assertEquals("sofa", sofaAssetId);

      // (6) Add the sofa.
      JsonNode added = callOk(client, "add_object", Map.of(
          "sceneId", ctx.sceneId(), "assetId", sofaAssetId, "name", "Sofa",
          "position", List.of(0.0, 0.425, 0.0), "expectedRevision", 1));
      String sofaObjectId = added.path("objectId").asText();
      System.out.println("[6] add_object: objectId=" + sofaObjectId
          + " revision=" + added.path("revision").asInt());
      assertFalse(sofaObjectId.isBlank());
      assertEquals(2, added.path("revision").asInt());
      assertEquals(2.0, added.path("dimensions").path("width").asDouble());

      // (7) Update the sofa position.
      JsonNode updated = callOk(client, "update_object", Map.of(
          "sceneId", ctx.sceneId(), "objectId", sofaObjectId,
          "position", List.of(1.0, 0.425, -1.0), "expectedRevision", 2));
      System.out.println("[7] update_object: revision=" + updated.path("revision").asInt()
          + " position=" + updated.path("object").path("position"));
      assertEquals(3, updated.path("revision").asInt());
      assertEquals(1.0, updated.path("object").path("position").get(0).asDouble());
      assertEquals(-1.0, updated.path("object").path("position").get(2).asDouble());
      assertEquals("sofa", updated.path("object").path("assetId").asText());

      // (8) Validate the layout.
      JsonNode validation = callOk(client, "validate_layout", Map.of("sceneId", ctx.sceneId()));
      System.out.println("[8] validate_layout: status=" + validation.path("status").asText());
      assertEquals("VALID", validation.path("status").asText());
      assertTrue(validation.path("schemaValid").asBoolean());

      // (9) Save the scene.
      JsonNode saved = callOk(client, "save_scene", Map.of(
          "sceneId", ctx.sceneId(), "description", "Verification run: room + sofa",
          "expectedRevision", 3));
      System.out.println("[9] save_scene: checkpointId=" + saved.path("checkpointId").asText()
          + " revision=" + saved.path("revision").asInt());
      assertFalse(saved.path("checkpointId").asText().isBlank());
      assertEquals(4, saved.path("revision").asInt());
    } finally {
      client.close();
    }

    // (10) Retrieve the persisted result via REST and confirm it.
    JsonNode scene = getScene(mvc, ctx);
    System.out.println("[10] GET /api/v1/scenes/" + ctx.sceneId()
        + ": revision=" + scene.path("revision").asInt()
        + " objects=" + scene.path("state").path("objects").size());
    assertEquals(4, scene.path("revision").asInt());
    JsonNode objects = scene.path("state").path("objects");
    assertEquals(6, objects.size(), "room (5) + sofa (1)");
    JsonNode sofa = null;
    boolean hasFloor = false;
    for (JsonNode o : objects) {
      if ("Sofa".equals(o.path("name").asText())) sofa = o;
      if ("Floor".equals(o.path("name").asText())) hasFloor = true;
    }
    assertTrue(hasFloor, "the room floor must be persisted");
    assertNotNull(sofa, "the sofa must be persisted");
    assertEquals("sofa", sofa.path("assetId").asText());
    assertEquals(1.0, sofa.path("position").get(0).asDouble());
    assertEquals(-1.0, sofa.path("position").get(2).asDouble());
    System.out.println("[10] persisted result confirmed: room + sofa at [1.0, 0.425, -1.0], revision 4");
  }
}

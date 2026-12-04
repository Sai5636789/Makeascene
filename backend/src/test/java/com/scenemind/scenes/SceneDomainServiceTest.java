package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.TestAuthHelper;
import com.scenemind.common.StaleRevisionException;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Service-level tests for SceneDomainService: object mutations, room
 * construction, revision guard, and input validation.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SceneDomainServiceTest {
  @Autowired MockMvc mvc;
  @Autowired SceneDomainService domain;
  @Autowired JdbcTemplate jdbc;
  @PersistenceContext EntityManager em;
  private static final ObjectMapper M = new ObjectMapper();

  private record Ctx(UUID ownerId, UUID sceneId) {}
  private Ctx setup() throws Exception {
    // Unique email per test: one test in this class commits its fixture
    // (the concurrency test ends the test transaction so worker threads
    // can see the scene), so a fixed email would collide on re-runs.
    String token = TestAuthHelper.registerAndLogin(mvc, "domain-" + UUID.randomUUID() + "@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
        .header("Authorization", "Bearer " + token).contentType("application/json")
        .content("{\"name\":\"Main Scene\"}")).andExpect(status().isCreated()).andReturn();
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    MvcResult me = mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    UUID ownerId = UUID.fromString(M.readTree(me.getResponse().getContentAsString()).path("id").asText());
    return new Ctx(ownerId, UUID.fromString(body.path("id").asText()));
  }

  private static ObjectNode box(String name, double x, double y, double z, double w, double h, double d) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", "box");
    o.set("position", M.createArrayNode().add(x).add(y).add(z));
    o.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    o.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("width", w); dims.put("height", h); dims.put("depth", d);
    o.set("dimensions", dims);
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#8b5a2b"); mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
    o.set("material", mat);
    o.put("visible", true);
    return o;
  }

  private static ObjectNode assetObject(String name, String assetId, double x, double y, double z) {
    ObjectNode o = M.createObjectNode();
    o.put("name", name); o.put("type", "asset"); o.put("assetId", assetId);
    o.set("position", M.createArrayNode().add(x).add(y).add(z));
    return o; // rotation/scale/material/dimensions defaulted by the service
  }

  private int versionCount(UUID sceneId) {
    em.flush();
    return jdbc.queryForObject("SELECT COUNT(*) FROM scene_versions WHERE scene_id = ?::uuid", Integer.class, sceneId.toString());
  }

  private JsonNode state(UUID sceneId, UUID ownerId) {
    return domain.toResponse(domain.get(sceneId, ownerId)).state();
  }

  @Test
  void addObjectFillsDefaultsBumpsRevisionAndWritesVersion() throws Exception {
    Ctx c = setup();
    SceneDomainService.ObjectResult result = domain.addObject(c.sceneId(), c.ownerId(), 0, assetObject("Sofa", "sofa", 0, 0.425, 0));
    assertEquals(1, result.scene().getRevision());
    assertNotNull(result.object().path("id").asText(null));
    assertEquals("sofa", result.object().path("assetId").asText());
    assertEquals(2.0, result.object().path("dimensions").path("width").asDouble(), 1e-9); // catalog dims filled in
    assertEquals(1, result.object().path("scale").get(0).asDouble(), 1e-9);
    assertEquals(1, state(c.sceneId(), c.ownerId()).path("objects").size());
    assertEquals(2, versionCount(c.sceneId())); // create rev 0 + add rev 1
  }

  @Test
  void staleRevisionThrowsStructured409WithCurrentRevision() throws Exception {
    Ctx c = setup();
    domain.addObject(c.sceneId(), c.ownerId(), 0, box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9));
    StaleRevisionException ex = assertThrows(StaleRevisionException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, box("Chair", 1, 0.4, 0, 0.5, 0.8, 0.5)));
    assertEquals(1, ex.getCurrentRevision());
    assertEquals(1, state(c.sceneId(), c.ownerId()).path("objects").size()); // nothing written
  }

  @Test
  void updateObjectMergesPatchAndPreservesUnspecifiedFields() throws Exception {
    Ctx c = setup();
    SceneDomainService.ObjectResult added = domain.addObject(c.sceneId(), c.ownerId(), 0, box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9));
    UUID id = UUID.fromString(added.object().path("id").asText());
    ObjectNode patch = M.createObjectNode();
    patch.set("position", M.createArrayNode().add(1).add(0.375).add(1));
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#ff0000");
    patch.set("material", mat); // partial material merge: metalness/roughness preserved
    Scene updated = domain.updateObject(c.sceneId(), c.ownerId(), 1, id, patch);
    assertEquals(2, updated.getRevision());
    JsonNode obj = state(c.sceneId(), c.ownerId()).path("objects").get(0);
    assertEquals(1.0, obj.path("position").get(0).asDouble(), 1e-9);
    assertEquals("#ff0000", obj.path("material").path("color").asText());
    assertEquals(0.8, obj.path("material").path("roughness").asDouble(), 1e-9);
    assertEquals(1.8, obj.path("dimensions").path("width").asDouble(), 1e-9);
  }

  @Test
  void removeObjectDeletesAndBumpsRevision() throws Exception {
    Ctx c = setup();
    SceneDomainService.ObjectResult added = domain.addObject(c.sceneId(), c.ownerId(), 0, box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9));
    UUID id = UUID.fromString(added.object().path("id").asText());
    Scene removed = domain.removeObject(c.sceneId(), c.ownerId(), 1, id);
    assertEquals(2, removed.getRevision());
    assertEquals(0, state(c.sceneId(), c.ownerId()).path("objects").size());
    assertThrows(java.util.NoSuchElementException.class,
        () -> domain.removeObject(c.sceneId(), c.ownerId(), 2, id));
  }

  @Test
  void invalidInputIsRejected() throws Exception {
    Ctx c = setup();
    // unknown assetId
    assertThrows(ResponseStatusException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, assetObject("Mystery", "no-such-asset", 0, 0.5, 0)));
    // non-positive dimension
    ObjectNode badDims = box("Bad", 0, 0.5, 0, -1, 0.5, 0.5);
    assertThrows(ResponseStatusException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, badDims));
    // zero scale
    ObjectNode badScale = box("Bad", 0, 0.5, 0, 1, 0.5, 0.5);
    badScale.set("scale", M.createArrayNode().add(0).add(1).add(1));
    assertThrows(ResponseStatusException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, badScale));
    // malformed UUID id
    ObjectNode badId = box("Bad", 0, 0.5, 0, 1, 0.5, 0.5);
    badId.put("id", "not-a-uuid");
    assertThrows(ResponseStatusException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, badId));
    // non-finite number (1e999 parses to Infinity)
    JsonNode badNum = M.readTree("{\"name\":\"Bad\",\"type\":\"box\",\"position\":[1e999,0,0],"
        + "\"rotation\":[0,0,0],\"scale\":[1,1,1],\"dimensions\":{\"width\":1,\"height\":1,\"depth\":1},"
        + "\"material\":{\"color\":\"#ffffff\"},\"visible\":true}");
    assertThrows(ResponseStatusException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, badNum));
    assertEquals(0, domain.get(c.sceneId(), c.ownerId()).getRevision()); // nothing persisted
  }

  @Test
  void createRoomBuildsFloorAndFourWallsAndReplacesOnSecondCall() throws Exception {
    Ctx c = setup();
    SceneDomainService.RoomCreation room = domain.createRoom(c.sceneId(), c.ownerId(), 0,
        6, 4, 2.6, 0.1, M.readTree("\"#9c8a70\""), null, false);
    assertEquals(1, room.scene().getRevision());
    assertEquals(5, room.objectIds().size());
    assertEquals(java.util.List.of("Floor", "Wall North", "Wall South", "Wall East", "Wall West"), room.names());
    JsonNode objects = state(c.sceneId(), c.ownerId()).path("objects");
    assertEquals(5, objects.size());
    JsonNode floor = objects.get(0);
    assertEquals("Floor", floor.path("name").asText());
    assertEquals("plane", floor.path("type").asText());
    assertEquals(6.0, floor.path("dimensions").path("width").asDouble(), 1e-9);
    assertEquals(4.0, floor.path("dimensions").path("height").asDouble(), 1e-9);
    assertEquals(-Math.PI / 2, floor.path("rotation").get(0).asDouble(), 1e-9);
    JsonNode north = objects.get(1);
    assertEquals("Wall North", north.path("name").asText());
    assertEquals(2.6, north.path("dimensions").path("height").asDouble(), 1e-9);
    assertEquals(1.3, north.path("position").get(1).asDouble(), 1e-9); // standing on the floor
    assertEquals(-2.0, north.path("position").get(2).asDouble(), 1e-9);
    assertEquals(6.2, north.path("dimensions").path("width").asDouble(), 1e-9); // spans width + 2*thickness
    // second call replaces the room instead of duplicating it
    SceneDomainService.RoomCreation room2 = domain.createRoom(c.sceneId(), c.ownerId(), 1,
        5, 5, 3.0, 0.15, null, null, true);
    assertEquals(2, room2.scene().getRevision());
    assertEquals(6, room2.objectIds().size()); // + Ceiling
    assertEquals(6, state(c.sceneId(), c.ownerId()).path("objects").size());
  }

  @Test
  void updateMaterialAndLighting() throws Exception {
    Ctx c = setup();
    SceneDomainService.ObjectResult added = domain.addObject(c.sceneId(), c.ownerId(), 0, box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9));
    UUID id = UUID.fromString(added.object().path("id").asText());
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#00ff00");
    Scene s1 = domain.updateMaterial(c.sceneId(), c.ownerId(), 1, id, mat);
    assertEquals(2, s1.getRevision());
    assertEquals("#00ff00", state(c.sceneId(), c.ownerId()).path("objects").get(0).path("material").path("color").asText());
    ObjectNode lighting = M.createObjectNode();
    ObjectNode ambient = M.createObjectNode(); ambient.put("intensity", 0.9);
    lighting.set("ambient", ambient);
    Scene s2 = domain.updateLighting(c.sceneId(), c.ownerId(), 2, lighting);
    assertEquals(3, s2.getRevision());
    JsonNode light = state(c.sceneId(), c.ownerId()).path("lighting");
    assertEquals(0.9, light.path("ambient").path("intensity").asDouble(), 1e-9);
    assertEquals(1.2, light.path("directional").path("intensity").asDouble(), 1e-9); // untouched part preserved
  }

  @Test
  void concurrentMutationsWithSameRevisionLoseWith409Not500() throws Exception {
    Ctx c = setup();
    // The fixture was created inside the test's transaction (MockMvc joins
    // it); worker threads run on other connections, so commit it first or
    // they cannot see the scene at all.
    org.springframework.test.context.transaction.TestTransaction.flagForCommit();
    org.springframework.test.context.transaction.TestTransaction.end();
    // Two threads race the same expectedRevision (0): both pass the stale
    // check, exactly one may persist revision 1. The loser must get a
    // StaleRevisionException (rendered as a structured 409), never a 500
    // duplicate-key violation on scene_versions(scene_id, revision).
    var pool = java.util.concurrent.Executors.newFixedThreadPool(2);
    var start = new java.util.concurrent.CountDownLatch(1);
    var done = new java.util.concurrent.CountDownLatch(2);
    var outcomes = new java.util.concurrent.ConcurrentLinkedQueue<String>();
    for (int i = 0; i < 2; i++) {
      final int n = i;
      pool.submit(() -> {
        try {
          start.await();
          domain.addObject(c.sceneId(), c.ownerId(), 0, box("Box" + n, n, 0.375, 0, 1, 0.75, 1));
          outcomes.add("OK");
        } catch (StaleRevisionException e) {
          outcomes.add("STALE:" + e.getCurrentRevision());
        } catch (Exception e) {
          outcomes.add("OTHER:" + e.getClass().getSimpleName());
        } finally {
          done.countDown();
        }
      });
    }
    start.countDown();
    assertTrue(done.await(30, java.util.concurrent.TimeUnit.SECONDS));
    pool.shutdown();
    assertEquals(2, outcomes.size());
    assertTrue(outcomes.contains("OK"), "one mutation must succeed, got " + outcomes);
    assertTrue(outcomes.stream().anyMatch(o -> o.startsWith("STALE:")),
        "the loser must get a stale-revision 409, got " + outcomes);
    // No persistence context is active in this thread anymore (the test
    // transaction was ended above), so count straight from JDBC.
    int rows = jdbc.queryForObject("SELECT COUNT(*) FROM scene_versions WHERE scene_id = ?::uuid",
        Integer.class, c.sceneId().toString());
    assertEquals(2, rows, "create row + exactly one mutation row");
  }
}

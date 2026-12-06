package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP tests for POST /api/v1/scenes/{id}/import: happy path (export →
 * import, revision bump, content matches), the two invalid-import
 * rejections (bad schema, spatial collision) with 400 + a message naming
 * the failed check, and the revision/ownership guards.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SceneImportApiTest {
  @Autowired MockMvc mvc;
  private static final ObjectMapper M = new ObjectMapper();

  private record Ctx(String token, String projectId, String sceneId) {}
  private Ctx setup() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "import-" + UUID.randomUUID() + "@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
        .header("Authorization", "Bearer " + token).contentType("application/json")
        .content("{\"name\":\"Main Scene\"}")).andExpect(status().isCreated()).andReturn();
    String sceneId = M.readTree(r.getResponse().getContentAsString()).path("id").asText();
    return new Ctx(token, projectId, sceneId);
  }

  private JsonNode getScene(Ctx c) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  private int revision(Ctx c) throws Exception { return getScene(c).path("revision").asInt(); }

  /** Builds a valid scene document: room 6x5 + one sofa, as a JSON string. */
  private String validDoc(String sceneId, int revision) throws Exception {
    ObjectNode doc = M.createObjectNode();
    doc.put("sceneId", sceneId); doc.put("schemaVersion", 1); doc.put("revision", revision);
    doc.put("name", "Main Scene"); doc.put("units", "meters");
    ArrayNode objects = M.createArrayNode();
    objects.add(roomObj("Floor", "plane", new double[]{0, 0, 0}, new double[]{-Math.PI / 2, 0, 0},
        dims(6.0, 5.0, null, null, null, null)));
    objects.add(roomObj("Wall North", "box", new double[]{0, 1.35, -2.5}, new double[]{0, 0, 0},
        dims(6.3, 2.7, 0.15, null, null, null)));
    objects.add(roomObj("Wall South", "box", new double[]{0, 1.35, 2.5}, new double[]{0, 0, 0},
        dims(6.3, 2.7, 0.15, null, null, null)));
    objects.add(roomObj("Wall East", "box", new double[]{3, 1.35, 0}, new double[]{0, 0, 0},
        dims(0.15, 2.7, 5.0, null, null, null)));
    objects.add(roomObj("Wall West", "box", new double[]{-3, 1.35, 0}, new double[]{0, 0, 0},
        dims(0.15, 2.7, 5.0, null, null, null)));
    objects.add(assetObj("Sofa", "sofa", new double[]{0, 0.425, 0}));
    doc.set("objects", objects);
    ObjectNode lighting = M.createObjectNode();
    ObjectNode ambient = M.createObjectNode(); ambient.put("intensity", 0.6); ambient.put("color", "#ffffff");
    ObjectNode directional = M.createObjectNode(); directional.put("intensity", 1.2); directional.put("color", "#ffffff");
    directional.set("position", M.createArrayNode().add(5).add(8).add(5)); directional.put("castShadow", true);
    lighting.set("ambient", ambient); lighting.set("directional", directional);
    doc.set("lighting", lighting);
    ObjectNode env = M.createObjectNode(); env.put("backgroundColor", "#1a1d21"); env.put("gridVisible", true); env.put("gridSize", 20);
    doc.set("environment", env);
    return M.writeValueAsString(doc);
  }

  private ObjectNode roomObj(String name, String type, double[] pos, double[] rot, ObjectNode dimensions) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", type);
    o.set("position", vec(pos)); o.set("rotation", vec(rot)); o.set("scale", vec(new double[]{1, 1, 1}));
    o.set("dimensions", dimensions);
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#e8e4dc"); mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
    o.set("material", mat);
    o.put("visible", true);
    return o;
  }

  private ObjectNode assetObj(String name, String assetId, double[] pos) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", "asset"); o.put("assetId", assetId);
    o.set("position", vec(pos)); o.set("rotation", vec(new double[]{0, 0, 0})); o.set("scale", vec(new double[]{1, 1, 1}));
    ObjectNode dims = M.createObjectNode();
    switch (assetId) {
      case "sofa" -> { dims.put("width", 2.0); dims.put("height", 0.85); dims.put("depth", 0.9); }
      default -> throw new IllegalArgumentException(assetId);
    }
    o.set("dimensions", dims);
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#4a6fa5"); mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
    o.set("material", mat);
    o.put("visible", true);
    return o;
  }

  private ObjectNode dims(Double width, Double height, Double depth, Double radius, Double radiusTop, Double radiusBottom) {
    ObjectNode d = M.createObjectNode();
    if (width != null) d.put("width", width);
    if (height != null) d.put("height", height);
    if (depth != null) d.put("depth", depth);
    if (radius != null) d.put("radius", radius);
    if (radiusTop != null) d.put("radiusTop", radiusTop);
    if (radiusBottom != null) d.put("radiusBottom", radiusBottom);
    return d;
  }

  private ArrayNode vec(double[] v) { ArrayNode a = M.createArrayNode(); for (double d : v) a.add(d); return a; }

  private MvcResult doImport(Ctx c, int expectedRevision, String body) throws Exception {
    return mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/import?expectedRevision=" + expectedRevision)
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(body)).andReturn();
  }

  @Test
  void importHappyPathExportsAndReimportsWithRevisionBump() throws Exception {
    Ctx c = setup();
    assertEquals(0, revision(c));
    // Import a valid document into the empty scene: revision 0 -> 1.
    MvcResult r = doImport(c, 0, validDoc(c.sceneId(), 0));
    assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
    JsonNode imported = M.readTree(r.getResponse().getContentAsString());
    assertEquals(1, imported.path("revision").asInt());
    assertEquals(6, imported.path("state").path("objects").size());
    assertEquals(c.sceneId(), imported.path("state").path("sceneId").asText());

    // Export via GET, then import the export back: revision 1 -> 2, content matches.
    JsonNode exported = getScene(c).path("state");
    MvcResult r2 = doImport(c, 1, M.writeValueAsString(exported));
    assertEquals(200, r2.getResponse().getStatus(), r2.getResponse().getContentAsString());
    JsonNode reimported = M.readTree(r2.getResponse().getContentAsString());
    assertEquals(2, reimported.path("revision").asInt());
    assertEquals(exported.path("objects").size(), reimported.path("state").path("objects").size());
    assertEquals(exported.path("objects").get(5).path("name").asText(),
        reimported.path("state").path("objects").get(5).path("name").asText());
    assertEquals(exported.path("objects").get(5).path("position").toString(),
        reimported.path("state").path("objects").get(5).path("position").toString());
    // Two version rows were written for the two imports (plus the create row).
    MvcResult versions = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
        .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    assertEquals(3, M.readTree(versions.getResponse().getContentAsString()).size());
  }

  @Test
  void importAcceptsDocumentExportedFromAnotherScene() throws Exception {
    Ctx c = setup();
    // The document's sceneId/name/revision are normalized to the target scene.
    String foreign = validDoc(UUID.randomUUID().toString(), 7).replace("Main Scene", "Some Other Scene");
    MvcResult r = doImport(c, 0, foreign);
    assertEquals(200, r.getResponse().getStatus(), r.getResponse().getContentAsString());
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    assertEquals(c.sceneId(), body.path("state").path("sceneId").asText());
    assertEquals("Main Scene", body.path("name").asText());
    assertEquals("Main Scene", body.path("state").path("name").asText());
    assertEquals(1, body.path("revision").asInt());
  }

  @Test
  void importRejectsBadSchemaWith400NamingSchemaValidation() throws Exception {
    Ctx c = setup();
    // Missing required fields (no lighting/environment), wrong name type.
    String bad = "{\"sceneId\":\"" + c.sceneId() + "\",\"schemaVersion\":1,\"revision\":0,"
        + "\"name\":123,\"units\":\"meters\",\"objects\":[]}";
    MvcResult r = doImport(c, 0, bad);
    assertEquals(400, r.getResponse().getStatus());
    String msg = M.readTree(r.getResponse().getContentAsString()).path("message").asText();
    assertTrue(msg.contains("schema validation"), "message should name schema validation: " + msg);
    assertEquals(0, revision(c)); // nothing was written
  }

  @Test
  void importRejectsSpatialCollisionWith400NamingSpatialValidation() throws Exception {
    Ctx c = setup();
    // Schema-valid, but two sofas at the same spot collide.
    ObjectNode doc = (ObjectNode) M.readTree(validDoc(c.sceneId(), 0));
    ArrayNode objects = (ArrayNode) doc.path("objects");
    ObjectNode secondSofa = assetObj("Sofa Two", "sofa", new double[]{0, 0.425, 0});
    objects.add(secondSofa);
    MvcResult r = doImport(c, 0, M.writeValueAsString(doc));
    assertEquals(400, r.getResponse().getStatus());
    String msg = M.readTree(r.getResponse().getContentAsString()).path("message").asText();
    assertTrue(msg.contains("spatial validation"), "message should name spatial validation: " + msg);
    assertTrue(msg.contains("COLLISION"), "message should name the issue: " + msg);
    assertTrue(msg.contains("intersect"), "message should explain why: " + msg);
    assertEquals(0, revision(c)); // nothing was written
  }

  @Test
  void importRejectsUnknownAssetWith400() throws Exception {
    Ctx c = setup();
    ObjectNode doc = (ObjectNode) M.readTree(validDoc(c.sceneId(), 0));
    ArrayNode objects = (ArrayNode) doc.path("objects");
    ObjectNode ghost = assetObj("Ghost", "sofa", new double[]{2, 0.425, 1});
    ghost.put("assetId", "no-such-asset");
    objects.add(ghost);
    MvcResult r = doImport(c, 0, M.writeValueAsString(doc));
    assertEquals(400, r.getResponse().getStatus());
    String msg = M.readTree(r.getResponse().getContentAsString()).path("message").asText();
    assertTrue(msg.contains("spatial validation"), "message should name spatial validation: " + msg);
    assertTrue(msg.contains("INVALID_ASSET_REFERENCE"), "message should name the issue: " + msg);
    assertEquals(0, revision(c));
  }

  @Test
  void importRequiresExpectedRevision() throws Exception {
    Ctx c = setup();
    MvcResult r = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/import")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(validDoc(c.sceneId(), 0)))
        .andExpect(status().isBadRequest()).andReturn();
    String msg = M.readTree(r.getResponse().getContentAsString()).path("message").asText();
    assertTrue(msg.contains("expectedRevision"), "message should name expectedRevision: " + msg);
  }

  @Test
  void importStaleRevisionReturns409() throws Exception {
    Ctx c = setup();
    doImport(c, 0, validDoc(c.sceneId(), 0));
    assertEquals(1, revision(c));
    MvcResult r = doImport(c, 0, validDoc(c.sceneId(), 1));
    assertEquals(409, r.getResponse().getStatus());
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    assertEquals("STALE_REVISION", body.path("code").asText());
    assertEquals(1, body.path("currentRevision").asInt());
  }

  @Test
  void importCrossOwnerReturns404() throws Exception {
    Ctx c = setup();
    String other = TestAuthHelper.registerAndLogin(mvc, "import-other-" + UUID.randomUUID() + "@test.local");
    MvcResult r = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/import?expectedRevision=0")
        .header("Authorization", "Bearer " + other).contentType("application/json")
        .content(validDoc(c.sceneId(), 0)))
        .andExpect(status().isNotFound()).andReturn();
    assertEquals(0, revision(c));
  }

  @Test
  void importUnknownSceneReturns404() throws Exception {
    Ctx c = setup();
    mvc.perform(post("/api/v1/scenes/" + UUID.randomUUID() + "/import?expectedRevision=0")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(validDoc(c.sceneId(), 0)))
        .andExpect(status().isNotFound());
  }

  @Test
  void importWorksOnProjectScopedMirror() throws Exception {
    Ctx c = setup();
    MvcResult r = mvc.perform(post("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId() + "/import?expectedRevision=0")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(validDoc(c.sceneId(), 0)))
        .andExpect(status().isOk()).andReturn();
    assertEquals(1, M.readTree(r.getResponse().getContentAsString()).path("revision").asInt());
  }
}

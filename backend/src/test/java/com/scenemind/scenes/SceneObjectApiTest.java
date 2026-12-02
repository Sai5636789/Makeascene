package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import static org.hamcrest.Matchers.hasItem;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP tests for the object/room/validate/catalog endpoints, including the
 * full object lifecycle, the structured 409, and Day 1 PUT compatibility.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SceneObjectApiTest {
  @Autowired MockMvc mvc;
  private static final ObjectMapper M = new ObjectMapper();

  private record Ctx(String token, String projectId, String sceneId) {}
  private Ctx setup() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "objapi@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
        .header("Authorization", "Bearer " + token).contentType("application/json")
        .content("{\"name\":\"Main Scene\"}")).andExpect(status().isCreated()).andReturn();
    String sceneId = M.readTree(r.getResponse().getContentAsString()).path("id").asText();
    return new Ctx(token, projectId, sceneId);
  }

  private static String sofaBody(int rev, double x, double z) {
    return "{\"expectedRevision\":" + rev + ",\"object\":{\"name\":\"Sofa\",\"type\":\"asset\","
        + "\"assetId\":\"sofa\",\"position\":[" + x + ",0.425," + z + "]}}";
  }

  private JsonNode getScene(Ctx c) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  @Test
  void fullObjectLifecycleOverHttp() throws Exception {
    Ctx c = setup();
    // GET top-level scene: full document, revision 0
    assertEquals(0, getScene(c).path("revision").asInt());
    assertEquals(0, getScene(c).path("state").path("objects").size());

    // POST object -> 201, catalog dimensions filled, revision 1
    MvcResult added = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(0, 0, 0)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.revision").value(1))
        .andExpect(jsonPath("$.object.assetId").value("sofa"))
        .andExpect(jsonPath("$.object.dimensions.width").value(2.0)).andReturn();
    String objectId = M.readTree(added.getResponse().getContentAsString()).path("object").path("id").asText();
    assertFalse(objectId.isBlank());

    // PATCH position -> 200, revision 2, material preserved
    mvc.perform(patch("/api/v1/scenes/" + c.sceneId() + "/objects/" + objectId)
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":1,\"position\":[1,0.425,1]}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revision").value(2))
        .andExpect(jsonPath("$.object.position[0]").value(1.0))
        .andExpect(jsonPath("$.object.material.color").value("#cccccc"));

    // DELETE -> 200, revision 3, object gone
    mvc.perform(delete("/api/v1/scenes/" + c.sceneId() + "/objects/" + objectId)
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":2}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.revision").value(3))
        .andExpect(jsonPath("$.removedId").value(objectId));
    assertEquals(0, getScene(c).path("state").path("objects").size());
  }

  @Test
  void staleRevisionReturnsStructured409() throws Exception {
    Ctx c = setup();
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(0, 0, 0))).andExpect(status().isCreated());
    MvcResult r = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(0, 2, 2)))
        .andExpect(status().isConflict()).andReturn();
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    assertEquals("STALE_REVISION", body.path("code").asText());
    assertEquals(1, body.path("currentRevision").asInt());
    assertTrue(body.path("message").asText().contains("Stale revision"));
  }

  @Test
  void invalidObjectInputReturns400() throws Exception {
    Ctx c = setup();
    // unknown assetId
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":0,\"object\":{\"name\":\"X\",\"type\":\"asset\",\"assetId\":\"nope\",\"position\":[0,0.5,0]}}"))
        .andExpect(status().isBadRequest());
    // zero scale
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":0,\"object\":{\"name\":\"X\",\"type\":\"box\",\"position\":[0,0.5,0],\"scale\":[0,1,1],\"dimensions\":{\"width\":1,\"height\":1,\"depth\":1},\"material\":{\"color\":\"#ffffff\"}}}"))
        .andExpect(status().isBadRequest());
    // malformed UUID in the path
    mvc.perform(patch("/api/v1/scenes/" + c.sceneId() + "/objects/not-a-uuid")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":0,\"position\":[0,0.5,0]}"))
        .andExpect(status().isBadRequest());
    // missing expectedRevision
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"object\":{\"name\":\"X\",\"type\":\"box\",\"position\":[0,0.5,0]}}"))
        .andExpect(status().isBadRequest());
    assertEquals(0, getScene(c).path("revision").asInt());
  }

  @Test
  void roomEndpointBuildsRoomAndValidatesClean() throws Exception {
    Ctx c = setup();
    MvcResult r = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/room")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":0,\"width\":6,\"depth\":4,\"height\":2.6,\"wallThickness\":0.1}"))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.revision").value(1))
        .andExpect(jsonPath("$.objectIds.length()").value(5))
        .andExpect(jsonPath("$.room.width").value(6.0)).andReturn();
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    assertEquals("Floor", body.path("names").get(0).asText());
    assertEquals(5, getScene(c).path("state").path("objects").size());

    // an empty room validates clean
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/validate")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json").content("{}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("VALID"));
  }

  @Test
  void validateDetectsCollisionOverHttp() throws Exception {
    Ctx c = setup();
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/room")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"expectedRevision\":0,\"width\":10,\"depth\":10,\"height\":2.6,\"wallThickness\":0.1}"))
        .andExpect(status().isCreated());
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(1, 0, 0))).andExpect(status().isCreated());
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(2, 0, 0))).andExpect(status().isCreated());
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/validate")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json").content("{}"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.status").value("INVALID"))
        .andExpect(jsonPath("$.issues[0].type").value("COLLISION"))
        .andExpect(jsonPath("$.suggestions[0].suggestedPosition").exists());
  }

  @Test
  void projectScopedMirrorWorks() throws Exception {
    Ctx c = setup();
    mvc.perform(post("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(0, 0, 0)))
        .andExpect(status().isCreated())
        .andExpect(jsonPath("$.revision").value(1));
  }

  @Test
  void catalogEndpointsServeSeededData() throws Exception {
    Ctx c = setup();
    mvc.perform(get("/api/v1/assets").header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(15))
        .andExpect(jsonPath("$[?(@.id=='sofa')].name", hasItem("Sofa")))
        .andExpect(jsonPath("$[?(@.id=='sofa')].category", hasItem("Living")))
        .andExpect(jsonPath("$[?(@.id=='sofa')].dimensions.width", hasItem(2.0)))
        .andExpect(jsonPath("$[?(@.id=='sofa')].dimensions.height", hasItem(0.85)))
        .andExpect(jsonPath("$[?(@.id=='sofa')].dimensions.depth", hasItem(0.9)))
        .andExpect(jsonPath("$[?(@.id=='sofa')].license", hasItem("Procedural (SceneMind, CC0)")))
        .andExpect(jsonPath("$[?(@.id=='bed')].dimensions.width", hasItem(2.0)));
    mvc.perform(get("/api/v1/assets/sofa").header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.id").value("sofa"))
        .andExpect(jsonPath("$.pivotConvention").value("center"));
    mvc.perform(get("/api/v1/assets/nope").header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/assets").header("Authorization", "Bearer " + c.token())
        .param("category", "Living"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.length()").value(4));
  }

  @Test
  void crossOwnerAccessIsDeniedAndDay1PutStillWorks() throws Exception {
    Ctx c = setup();
    String otherToken = TestAuthHelper.registerAndLogin(mvc, "other@test.local");
    mvc.perform(get("/api/v1/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + otherToken)).andExpect(status().isNotFound());
    // Day 1 full-document PUT still works after object-level mutations
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(sofaBody(0, 0, 0))).andExpect(status().isCreated());
    JsonNode doc = getScene(c).path("state");
    MvcResult saved = mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(doc)))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(2)).andReturn();
    assertEquals(1, M.readTree(saved.getResponse().getContentAsString()).path("state").path("objects").size());
  }
}

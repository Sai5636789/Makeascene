package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SceneApiTest {
  @Autowired MockMvc mvc;
  @Autowired JdbcTemplate jdbc;
  @PersistenceContext EntityManager em;
  private static final ObjectMapper M = new ObjectMapper();

  private record Ctx(String token, String projectId, String sceneId, JsonNode doc) {}
  private Ctx setup() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "scene@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
        .header("Authorization", "Bearer " + token).contentType("application/json")
        .content("{\"name\":\"Main Scene\"}"))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.revision").value(0)).andReturn();
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    return new Ctx(token, projectId, body.path("id").asText(), body.path("state"));
  }

  @Test
  void createGetSaveIncrementsRevisionAndWritesVersion() throws Exception {
    Ctx c = setup();
    assertEquals(0, c.doc().path("revision").asInt());
    assertEquals(1, c.doc().path("schemaVersion").asInt());
    // save with current revision 0 -> becomes 1
    MvcResult saved = mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(c.doc())))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1)).andReturn();
    JsonNode doc2 = M.readTree(saved.getResponse().getContentAsString()).path("state");
    assertEquals(1, doc2.path("revision").asInt());
    // get returns stored JSONB
    mvc.perform(get("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andExpect(jsonPath("$.revision").value(1))
        .andExpect(jsonPath("$.state.sceneId").value(c.sceneId()));
    // two version rows: create (rev 0) + save (rev 1) — flush JPA first so the JDBC query sees them
    em.flush();
    Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM scene_versions WHERE scene_id = ?::uuid",
        Integer.class, c.sceneId());
    assertEquals(2, count);
  }

  @Test
  void staleRevisionGets409() throws Exception {
    Ctx c = setup();
    // first save bumps to 1
    mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(c.doc()))).andExpect(status().isOk());
    // replay the same rev-0 document -> stale
    mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(c.doc()))).andExpect(status().isConflict());
  }

  @Test
  void invalidSceneGets400() throws Exception {
    Ctx c = setup();
    JsonNode bad = M.readTree("{\"sceneId\":\"" + c.sceneId() + "\",\"schemaVersion\":99,\"revision\":0}");
    mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(bad))).andExpect(status().isBadRequest());
  }

  @Test
  void sceneIdMismatchGets400() throws Exception {
    Ctx c = setup();
    JsonNode doc = M.readTree(M.writeValueAsString(c.doc()));
    ((com.fasterxml.jackson.databind.node.ObjectNode) doc).put("sceneId", java.util.UUID.randomUUID().toString());
    mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content(M.writeValueAsString(doc))).andExpect(status().isBadRequest());
  }

  @Test
  void assetRecordEndpoint() throws Exception {
    Ctx c = setup();
    mvc.perform(post("/api/v1/projects/" + c.projectId() + "/assets")
        .header("Authorization", "Bearer " + c.token()).contentType("application/json")
        .content("{\"name\":\"Chair model\",\"type\":\"model/gltf\",\"url\":\"https://example.com/chair.glb\"}"))
        .andExpect(status().isCreated()).andExpect(jsonPath("$.name").value("Chair model"));
  }
}

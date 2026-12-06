package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

/**
 * HTTP tests for GET /api/v1/templates: lists the three seeded template
 * scenes (id = stable slug, name, description, sceneId, projectId) in
 * definition order; empty when nothing is seeded; unauthenticated → 403.
 * The seeder itself is skipped under the "test" profile, so the test
 * seeds the same way the seeder would: template documents built by
 * SceneTemplates, saved through the normal PUT save.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
@TestPropertySource(properties = "scenemind.demo.email=templates-demo@test.local")
class TemplateApiTest {
  @Autowired MockMvc mvc;
  @Autowired SceneTemplates templates;
  private static final ObjectMapper M = new ObjectMapper();
  // The demo user for this class: the real demo@scenemind.local already
  // exists in the shared test database (seeded by the live backend), so
  // registering it here would 409 — this address plays the demo role.
  private static final String DEMO_EMAIL = "templates-demo@test.local";

  /** Creates the demo user's Templates project with all three template scenes, returns the project id. */
  private String seedTemplates(String token) throws Exception {
    String projectId = TestAuthHelper.createProject(mvc, token, SceneTemplates.PROJECT_NAME);
    for (var def : templates.definitions()) {
      MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
          .header("Authorization", "Bearer " + token).contentType("application/json")
          .content("{\"name\":\"" + def.name() + "\"}")).andExpect(status().isCreated()).andReturn();
      String sceneId = M.readTree(r.getResponse().getContentAsString()).path("id").asText();
      ObjectNode doc = templates.build(def.slug(), UUID.fromString(sceneId));
      mvc.perform(put("/api/v1/projects/" + projectId + "/scenes/" + sceneId)
          .header("Authorization", "Bearer " + token).contentType("application/json")
          .content(M.writeValueAsString(doc))).andExpect(status().isOk());
    }
    return projectId;
  }

  @Test
  void listsThreeTemplatesInDefinitionOrder() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, DEMO_EMAIL);
    String projectId = seedTemplates(token);
    MvcResult r = mvc.perform(get("/api/v1/templates")
        .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    JsonNode list = M.readTree(r.getResponse().getContentAsString());
    assertEquals(3, list.size());
    assertEquals("modern-living-room", list.get(0).path("id").asText());
    assertEquals("Modern Living Room", list.get(0).path("name").asText());
    assertFalse(list.get(0).path("description").asText().isBlank());
    assertFalse(list.get(0).path("sceneId").asText().isBlank());
    assertEquals(projectId, list.get(0).path("projectId").asText());
    assertEquals("professional-office", list.get(1).path("id").asText());
    assertEquals("minimalist-bedroom", list.get(2).path("id").asText());
    // Every listed sceneId opens as a normal scene.
    for (JsonNode t : list) {
      MvcResult scene = mvc.perform(get("/api/v1/scenes/" + t.path("sceneId").asText())
          .header("Authorization", "Bearer " + token))
          .andExpect(status().isOk()).andReturn();
      assertEquals(1, M.readTree(scene.getResponse().getContentAsString()).path("revision").asInt());
      assertEquals(t.path("name").asText(),
          M.readTree(scene.getResponse().getContentAsString()).path("name").asText());
    }
  }

  @Test
  void emptyListWhenNothingSeeded() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "templates-empty-" + UUID.randomUUID() + "@test.local");
    MvcResult r = mvc.perform(get("/api/v1/templates")
        .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    assertEquals(0, M.readTree(r.getResponse().getContentAsString()).size());
  }

  @Test
  void unauthenticatedReturns403() throws Exception {
    mvc.perform(get("/api/v1/templates")).andExpect(status().isForbidden());
  }

  @Test
  void templatesBelongToDemoUserOnly() throws Exception {
    // A "Templates" project owned by another user is not the demo user's.
    String other = TestAuthHelper.registerAndLogin(mvc, "templates-other-" + UUID.randomUUID() + "@test.local");
    TestAuthHelper.createProject(mvc, other, SceneTemplates.PROJECT_NAME);
    MvcResult r = mvc.perform(get("/api/v1/templates")
        .header("Authorization", "Bearer " + other))
        .andExpect(status().isOk()).andReturn();
    assertEquals(0, M.readTree(r.getResponse().getContentAsString()).size());
  }
}

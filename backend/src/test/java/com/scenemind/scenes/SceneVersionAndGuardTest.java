package com.scenemind.scenes;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.TestAuthHelper;
import com.scenemind.agent.AgentRun;
import com.scenemind.agent.AgentRunRepository;
import com.scenemind.agent.AgentRunStatus;
import com.scenemind.common.ActiveAgentRunException;
import com.scenemind.common.AgentExecutionContext;
import com.scenemind.realtime.SceneEvent;
import com.scenemind.realtime.SceneEventPublisher;
import com.scenemind.realtime.SceneEventType;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Primary;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checkpoints (scene versions), restore, and the active-run guard.
 *
 * <p>The guard is exercised both ways: human REST mutations are rejected
 * with 409 {@code ACTIVE_AGENT_RUN} while a run row is active, and the
 * agent's own calls (domain call inside
 * {@link AgentExecutionContext#runAsAgent}, which is what the MCP tools
 * do) go through on the same scene. The end-to-end agent direction —
 * a real run's MCP tool call succeeding while its own run is active —
 * is covered by {@code AgentRunCheckpointTest}.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class SceneVersionAndGuardTest {
  private static final ObjectMapper M = new ObjectMapper();

  /** Records every published event, so restore can prove VERSION_RESTORED went out. */
  static final List<SceneEvent> PUBLISHED = new CopyOnWriteArrayList<>();

  @TestConfiguration
  static class RecordingPublisherConfig {
    @Bean
    @Primary
    SceneEventPublisher recordingPublisher() {
      // Subclass the real publisher and record instead of delivering:
      // the real publish() defers to afterCommit, the recording is
      // synchronous, which is what this test asserts on.
      return new SceneEventPublisher(null) {
        @Override
        public void publish(SceneEvent event) {
          PUBLISHED.add(event);
        }
      };
    }
  }

  @Autowired MockMvc mvc;
  @Autowired SceneDomainService domain;
  @Autowired AgentRunRepository runs;
  @Autowired JdbcTemplate jdbc;
  @PersistenceContext EntityManager em;

  private record Ctx(UUID ownerId, UUID projectId, UUID sceneId, String token) {}

  private Ctx setup() throws Exception {
    PUBLISHED.clear();
    String token = TestAuthHelper.registerAndLogin(mvc, "versions-" + UUID.randomUUID() + "@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    MvcResult r = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
        .header("Authorization", "Bearer " + token).contentType("application/json")
        .content("{\"name\":\"Main Scene\"}")).andExpect(status().isCreated()).andReturn();
    JsonNode body = M.readTree(r.getResponse().getContentAsString());
    MvcResult me = mvc.perform(get("/api/v1/auth/me").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    UUID ownerId = UUID.fromString(M.readTree(me.getResponse().getContentAsString()).path("id").asText());
    return new Ctx(ownerId, UUID.fromString(projectId), UUID.fromString(body.path("id").asText()), token);
  }

  private int versionCount(UUID sceneId) {
    em.flush(); // JdbcTemplate reads straight from JDBC, past the persistence context
    return jdbc.queryForObject("SELECT COUNT(*) FROM scene_versions WHERE scene_id = ?::uuid",
        Integer.class, sceneId.toString());
  }

  private JsonNode getScene(Ctx c) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + c.sceneId())
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  private JsonNode addBox(Ctx c, int expectedRevision, String name) throws Exception {
    ObjectNode obj = M.createObjectNode();
    obj.put("name", name); obj.put("type", "box");
    obj.set("position", M.createArrayNode().add(0).add(0.375).add(0));
    obj.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    obj.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("width", 1.8); dims.put("height", 0.75); dims.put("depth", 0.9);
    obj.set("dimensions", dims);
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#8b5a2b");
    mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
    obj.set("material", mat);
    obj.put("visible", true);
    ObjectNode body = M.createObjectNode();
    body.put("expectedRevision", expectedRevision);
    body.set("object", obj);
    MvcResult r = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content(M.writeValueAsString(body)))
        .andExpect(status().isCreated()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  private AgentRun saveRun(Ctx c, AgentRunStatus status) {
    AgentRun run = new AgentRun();
    run.setProjectId(c.projectId());
    run.setSceneId(c.sceneId());
    run.setStatus(status);
    run.setPrompt("guard test run");
    return runs.save(run);
  }

  @Test
  void manualSaveWritesVersionRow() throws Exception {
    Ctx c = setup();
    assertEquals(1, versionCount(c.sceneId())); // create writes rev 0
    JsonNode scene = getScene(c);
    assertEquals(0, scene.path("revision").asInt());
    MvcResult saved = mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content(M.writeValueAsString(scene.path("state"))))
        .andExpect(status().isOk()).andReturn();
    assertEquals(1, M.readTree(saved.getResponse().getContentAsString()).path("revision").asInt());
    assertEquals(2, versionCount(c.sceneId())); // create rev 0 + save rev 1
  }

  @Test
  void versionsListNewestFirstAndRestoreCreatesNewRevision() throws Exception {
    Ctx c = setup();
    addBox(c, 0, "Table");
    addBox(c, 1, "Chair");

    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode versions = M.readTree(listed.getResponse().getContentAsString());
    assertEquals(3, versions.size(), "create + 2 adds = 3 version rows");
    assertEquals(2, versions.get(0).path("revision").asInt(), "newest first");
    assertEquals(2, versions.get(0).path("objectCount").asInt());
    assertEquals(1, versions.get(1).path("revision").asInt());
    assertEquals(1, versions.get(1).path("objectCount").asInt());
    assertEquals(0, versions.get(2).path("revision").asInt());
    assertEquals(0, versions.get(2).path("objectCount").asInt());
    String rev1VersionId = versions.get(1).path("id").asText();

    // Restore the rev-1 version (Table only) as a new revision.
    MvcResult restored = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + rev1VersionId + "/restore")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 2}"))
        .andExpect(status().isOk()).andReturn();
    JsonNode restoredBody = M.readTree(restored.getResponse().getContentAsString());
    assertEquals(3, restoredBody.path("revision").asInt(), "restore bumps to a NEW revision");
    assertEquals(1, restoredBody.path("state").path("objects").size(), "restored state has only the Table");
    assertEquals("Table", restoredBody.path("state").path("objects").get(0).path("name").asText());

    // History is append-only: the old rows are all still there.
    MvcResult relisted = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode after = M.readTree(relisted.getResponse().getContentAsString());
    assertEquals(4, after.size());
    assertEquals(List.of(3, 2, 1, 0), List.of(
        after.get(0).path("revision").asInt(), after.get(1).path("revision").asInt(),
        after.get(2).path("revision").asInt(), after.get(3).path("revision").asInt()));

    // VERSION_RESTORED was published exactly once, with the restore details
    // (other mutations in this test also publish their own event types).
    List<SceneEvent> restoredEvents = PUBLISHED.stream()
        .filter(e -> e.eventType() == SceneEventType.VERSION_RESTORED).toList();
    assertEquals(1, restoredEvents.size(), "one VERSION_RESTORED event");
    SceneEvent event = restoredEvents.get(0);
    assertEquals(SceneEventType.VERSION_RESTORED, event.eventType());
    assertEquals(c.sceneId(), event.sceneId());
    assertEquals(c.projectId(), event.projectId());
    assertNull(event.runId());
    assertNull(event.objectId());
    assertEquals(3, event.revision());
    assertEquals(rev1VersionId, event.payload().path("restoredFromVersionId").asText());
    assertEquals(1, event.payload().path("restoredFromRevision").asInt());
    assertEquals(3, event.payload().path("newRevision").asInt());
    assertNotNull(event.eventId());
    assertNotNull(event.timestamp());
  }

  @Test
  void restoreRequiresCurrentRevisionAndKnownVersion() throws Exception {
    Ctx c = setup();
    addBox(c, 0, "Table");
    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    String versionId = M.readTree(listed.getResponse().getContentAsString()).get(0).path("id").asText();

    MvcResult stale = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + versionId + "/restore")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 0}"))
        .andExpect(status().isConflict()).andReturn();
    assertEquals("STALE_REVISION",
        M.readTree(stale.getResponse().getContentAsString()).path("code").asText());
    assertEquals(0, PUBLISHED.stream()
        .filter(e -> e.eventType() == SceneEventType.VERSION_RESTORED).count(),
        "a rejected restore publishes no VERSION_RESTORED");

    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + UUID.randomUUID() + "/restore")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 1}"))
        .andExpect(status().isNotFound());

    // A version from another scene reads as 404, not a cross-scene restore.
    Ctx other = setup();
    addBox(other, 0, "Other Table");
    MvcResult otherListed = mvc.perform(get("/api/v1/scenes/" + other.sceneId() + "/versions")
            .header("Authorization", "Bearer " + other.token()))
        .andExpect(status().isOk()).andReturn();
    String otherVersionId = M.readTree(otherListed.getResponse().getContentAsString()).get(0).path("id").asText();
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + otherVersionId + "/restore")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 1}"))
        .andExpect(status().isNotFound());
  }

  @Test
  void crossOwnerVersionsAndRestoreAre404AndUnauthenticatedIs403() throws Exception {
    Ctx c = setup();
    String otherToken = TestAuthHelper.registerAndLogin(mvc, "versions-other@test.local");
    mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + otherToken))
        .andExpect(status().isNotFound());
    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    String versionId = M.readTree(listed.getResponse().getContentAsString()).get(0).path("id").asText();
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + versionId + "/restore")
            .header("Authorization", "Bearer " + otherToken)
            .contentType("application/json").content("{\"expectedRevision\": 0}"))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions"))
        .andExpect(status().isForbidden());
  }

  @Test
  void humanMutationsBlockedDuringActiveRunAndAllowedAfter() throws Exception {
    Ctx c = setup();
    JsonNode added = addBox(c, 0, "Table");
    String objectId = added.path("object").path("id").asText();
    assertEquals(1, getScene(c).path("revision").asInt());

    AgentRun run = saveRun(c, AgentRunStatus.RUNNING);

    // Every human mutation shape is rejected with the structured 409.
    MvcResult addBlocked = mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/objects")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json")
            .content("{\"expectedRevision\": 1, \"object\": {\"name\": \"Chair\", \"type\": \"box\","
                + "\"position\": [1, 0.375, 0], \"rotation\": [0, 0, 0], \"scale\": [1, 1, 1],"
                + "\"dimensions\": {\"width\": 0.5, \"height\": 0.8, \"depth\": 0.5},"
                + "\"material\": {\"color\": \"#8b5a2b\"}, \"visible\": true}}"))
        .andExpect(status().isConflict()).andReturn();
    JsonNode addBody = M.readTree(addBlocked.getResponse().getContentAsString());
    assertEquals("ACTIVE_AGENT_RUN", addBody.path("code").asText());
    assertEquals(run.getId().toString(), addBody.path("runId").asText());
    assertEquals(c.sceneId().toString(), addBody.path("sceneId").asText());
    assertTrue(addBody.path("message").asText().contains("blocked"));

    mvc.perform(patch("/api/v1/scenes/" + c.sceneId() + "/objects/" + objectId)
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json")
            .content("{\"expectedRevision\": 1, \"position\": [1, 0.375, 1]}"))
        .andExpect(status().isConflict());
    mvc.perform(delete("/api/v1/scenes/" + c.sceneId() + "/objects/" + objectId)
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 1}"))
        .andExpect(status().isConflict());
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/room")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json")
            .content("{\"expectedRevision\": 1, \"width\": 6, \"depth\": 5, \"height\": 2.7, \"wallThickness\": 0.15}"))
        .andExpect(status().isConflict());
    JsonNode scene = getScene(c);
    mvc.perform(put("/api/v1/projects/" + c.projectId() + "/scenes/" + c.sceneId())
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content(M.writeValueAsString(scene.path("state"))))
        .andExpect(status().isConflict());
    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + c.sceneId() + "/versions")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk()).andReturn();
    String versionId = M.readTree(listed.getResponse().getContentAsString()).get(0).path("id").asText();
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/versions/" + versionId + "/restore")
            .header("Authorization", "Bearer " + c.token())
            .contentType("application/json").content("{\"expectedRevision\": 1}"))
        .andExpect(status().isConflict());

    // Reads are NOT blocked: the editor can keep reading while a run is active.
    mvc.perform(get("/api/v1/scenes/" + c.sceneId())
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/scenes/" + c.sceneId() + "/validate")
            .header("Authorization", "Bearer " + c.token()))
        .andExpect(status().isOk());
    assertEquals(1, getScene(c).path("revision").asInt(), "nothing was written while blocked");

    // Once the run is terminal, the same mutation succeeds.
    run.setStatus(AgentRunStatus.COMPLETED);
    runs.save(run);
    addBox(c, 1, "Chair");
    assertEquals(2, getScene(c).path("revision").asInt());
  }

  @Test
  void agentCallBypassesGuardAtDomainLevel() throws Exception {
    Ctx c = setup();
    saveRun(c, AgentRunStatus.RUNNING);

    // The agent's own mutation goes through on the same scene, same run.
    ObjectNode obj = M.createObjectNode();
    obj.put("name", "Agent Table"); obj.put("type", "box");
    obj.set("position", M.createArrayNode().add(0).add(0.375).add(0));
    obj.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    obj.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("width", 1.8); dims.put("height", 0.75); dims.put("depth", 0.9);
    obj.set("dimensions", dims);
    ObjectNode mat = M.createObjectNode(); mat.put("color", "#8b5a2b");
    mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
    obj.set("material", mat);
    obj.put("visible", true);
    SceneDomainService.ObjectResult result = AgentExecutionContext.runAsAgent(
        () -> domain.addObject(c.sceneId(), c.ownerId(), 0, obj));
    assertEquals(1, result.scene().getRevision());
    assertEquals(1, getScene(c).path("state").path("objects").size());

    // ...while a human call on the same thread, outside the agent context, is still blocked.
    ObjectNode humanObj = obj.deepCopy();
    humanObj.put("name", "Human Table");
    assertThrows(ActiveAgentRunException.class,
        () -> domain.addObject(c.sceneId(), c.ownerId(), 1, humanObj));
    assertEquals(1, getScene(c).path("revision").asInt(), "the blocked human call wrote nothing");
  }
}

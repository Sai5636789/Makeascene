package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.auth.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Agent-run REST API with Ollama down (the only model state in this VM):
 * create → 202 QUEUED → the async run fails with the clear
 * "Ollama is unavailable" error, rows persisted in agent_runs /
 * agent_tool_calls. Also covers owner scoping (cross-owner → 404),
 * cancel-on-terminal → 409, blank prompt → 400, and the scene run list.
 *
 * <p>Not {@code @Transactional}: the async run executes on its own thread
 * and needs committed setup data. Each test creates its own user/project/
 * scene and deletes the project afterwards.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentRunApiTest {
  private static final ObjectMapper M = new ObjectMapper();

  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @Autowired AgentRunRepository runs;
  @Autowired AgentToolCallRepository toolCalls;
  @Autowired AgentProperties props;
  @LocalServerPort int port;

  private String token;
  private String userId;
  private String projectId;
  private String sceneId;

  @BeforeEach
  void setup() throws Exception {
    // The async run's MCP client must reach THIS test server (random port).
    props.setMcpBaseUrl("http://[::1]:" + port);
    String email = "agentrun-" + UUID.randomUUID() + "@test.local";
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
            .contentType("application/json")
            .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Test\"}"))
        .andExpect(status().isCreated()).andReturn();
    JsonNode reg = M.readTree(r.getResponse().getContentAsString());
    token = reg.path("token").asText();
    userId = reg.path("userId").asText();
    MvcResult p = mvc.perform(post("/api/v1/projects")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Agent Run Studio\"}"))
        .andExpect(status().isCreated()).andReturn();
    projectId = M.readTree(p.getResponse().getContentAsString()).path("id").asText();
    MvcResult s = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Agent Run Scene\"}"))
        .andExpect(status().isCreated()).andReturn();
    sceneId = M.readTree(s.getResponse().getContentAsString()).path("id").asText();
  }

  @AfterEach
  void teardown() throws Exception {
    try {
      mvc.perform(delete("/api/v1/projects/" + projectId)
          .header("Authorization", "Bearer " + token)).andExpect(status().isNoContent());
    } catch (Exception ignored) { /* already gone */ }
    users.deleteById(UUID.fromString(userId));
  }

  @Test
  void createRunFailsWithOllamaUnavailableAndPersistsRows() throws Exception {
    MvcResult created = mvc.perform(post("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .content("{\"prompt\":\"Build a living room with a sofa and warm lighting\"}"))
        .andExpect(status().isAccepted()).andReturn();
    JsonNode body = M.readTree(created.getResponse().getContentAsString());
    String runId = body.path("id").asText();
    assertFalse(runId.isBlank());
    assertEquals(sceneId, body.path("sceneId").asText());
    assertEquals(projectId, body.path("projectId").asText());
    assertEquals("QUEUED", body.path("status").asText());
    assertEquals("Build a living room with a sofa and warm lighting", body.path("prompt").asText());
    assertTrue(body.path("summary").isNull());
    assertTrue(body.path("error").isNull());
    assertEquals(0, body.path("toolCallCount").asInt());

    JsonNode terminal = pollUntilTerminal(runId, 30_000);
    assertEquals("FAILED", terminal.path("status").asText());
    assertTrue(terminal.path("error").asText().startsWith("Ollama is unavailable"),
        "error must name Ollama clearly, got: " + terminal.path("error").asText());
    assertFalse(terminal.path("startedAt").isNull(), "startedAt must be set");
    assertFalse(terminal.path("finishedAt").isNull(), "finishedAt must be set");
    assertTrue(terminal.path("durationMs").asLong() >= 0);

    // Rows persisted: one run, no tool calls (the model was never reached).
    AgentRun run = runs.findById(UUID.fromString(runId)).orElseThrow();
    assertEquals(AgentRunStatus.FAILED, run.getStatus());
    assertEquals(0, toolCalls.countByAgentRunId(run.getId()));

    MvcResult tools = mvc.perform(get("/api/v1/agent-runs/" + runId + "/tools")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    assertEquals(0, M.readTree(tools.getResponse().getContentAsString()).size());
  }

  @Test
  void ollamaDownRunLeavesRevisionUnchanged() throws Exception {
    // The pre-run Ollama probe fails before any checkpoint is written, so
    // an Ollama-down run must not bump the scene revision (previously the
    // pre-run checkpoint alone moved a fresh scene 0 → 1).
    String runId = createRun();
    JsonNode terminal = pollUntilTerminal(runId, 30_000);
    assertEquals("FAILED", terminal.path("status").asText());
    assertTrue(terminal.path("error").asText().startsWith("Ollama is unavailable"));
    assertEquals(0, terminal.path("toolCallCount").asInt());

    MvcResult scene = mvc.perform(get("/api/v1/scenes/" + sceneId)
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    JsonNode sceneBody = M.readTree(scene.getResponse().getContentAsString());
    assertEquals(0, sceneBody.path("revision").asInt(),
        "no checkpoint was written, so the revision must still be 0");
    assertEquals(0, sceneBody.path("state").path("objects").size());

    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + sceneId + "/versions")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    JsonNode versions = M.readTree(listed.getResponse().getContentAsString());
    assertEquals(1, versions.size(), "only the creation version row; no pre-run checkpoint");
    assertEquals(0, versions.get(0).path("revision").asInt());
  }

  @Test
  void crossOwnerRunReadsAs404() throws Exception {
    String runId = createRun();
    var other = register("agentrun-other-");
    mvc.perform(get("/api/v1/agent-runs/" + runId)
            .header("Authorization", "Bearer " + other.token()))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/agent-runs/" + runId + "/cancel")
            .header("Authorization", "Bearer " + other.token()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/agent-runs/" + runId + "/tools")
            .header("Authorization", "Bearer " + other.token()))
        .andExpect(status().isNotFound());
    mvc.perform(get("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + other.token()))
        .andExpect(status().isNotFound());
    waitForTerminal(runId);
    users.deleteById(UUID.fromString(other.userId()));
  }

  @Test
  void cancelTerminalRunReturns409() throws Exception {
    String runId = createRun();
    waitForTerminal(runId);
    mvc.perform(post("/api/v1/agent-runs/" + runId + "/cancel")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isConflict());
  }

  @Test
  void blankPromptReturns400() throws Exception {
    mvc.perform(post("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"prompt\":\"  \"}"))
        .andExpect(status().isBadRequest());
    mvc.perform(post("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{}"))
        .andExpect(status().isBadRequest());
  }

  @Test
  void listRunsForScene() throws Exception {
    String runId = createRun();
    waitForTerminal(runId);
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    JsonNode list = M.readTree(r.getResponse().getContentAsString());
    assertEquals(1, list.size());
    assertEquals(runId, list.get(0).path("id").asText());
    assertEquals("FAILED", list.get(0).path("status").asText());
  }

  private String createRun() throws Exception {
    MvcResult created = mvc.perform(post("/api/v1/scenes/" + sceneId + "/agent-runs")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"prompt\":\"test prompt\"}"))
        .andExpect(status().isAccepted()).andReturn();
    return M.readTree(created.getResponse().getContentAsString()).path("id").asText();
  }

  private record Registered(String token, String userId) {}

  private Registered register(String prefix) throws Exception {
    String email = prefix + UUID.randomUUID() + "@test.local";
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
            .contentType("application/json")
            .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Other\"}"))
        .andExpect(status().isCreated()).andReturn();
    JsonNode reg = M.readTree(r.getResponse().getContentAsString());
    return new Registered(reg.path("token").asText(), reg.path("userId").asText());
  }

  /** Polls GET until the run reaches a terminal status (or the timeout expires). */
  private JsonNode pollUntilTerminal(String runId, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (true) {
      MvcResult r = mvc.perform(get("/api/v1/agent-runs/" + runId)
              .header("Authorization", "Bearer " + token))
          .andExpect(status().isOk()).andReturn();
      JsonNode body = M.readTree(r.getResponse().getContentAsString());
      String status = body.path("status").asText();
      if (status.equals("COMPLETED") || status.equals("FAILED")
          || status.equals("CANCELLED") || status.equals("PARTIALLY_COMPLETED")) {
        return body;
      }
      if (System.currentTimeMillis() > deadline) {
        fail("run " + runId + " did not reach a terminal status within " + timeoutMs + "ms; last: " + status);
      }
      Thread.sleep(200);
    }
  }

  private void waitForTerminal(String runId) throws Exception {
    pollUntilTerminal(runId, 30_000);
  }
}

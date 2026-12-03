package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.fail;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared setup/polling for the agent-run tests that drive the async
 * orchestrator (not {@code @Transactional}: the run executes on its own
 * thread and needs committed data).
 */
final class AgentRunTestSupport {
  static final ObjectMapper M = new ObjectMapper();

  record Ctx(String token, String userId, String projectId, String sceneId) {}

  private AgentRunTestSupport() {}

  static Ctx setupScene(MockMvc mvc, String emailPrefix) throws Exception {
    String email = emailPrefix + "-" + UUID.randomUUID() + "@test.local";
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
            .contentType("application/json")
            .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Test\"}"))
        .andExpect(status().isCreated()).andReturn();
    JsonNode reg = M.readTree(r.getResponse().getContentAsString());
    String token = reg.path("token").asText();
    String userId = reg.path("userId").asText();
    MvcResult p = mvc.perform(post("/api/v1/projects")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Agent Orchestrator Studio\"}"))
        .andExpect(status().isCreated()).andReturn();
    String projectId = M.readTree(p.getResponse().getContentAsString()).path("id").asText();
    MvcResult s = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Agent Orchestrator Scene\"}"))
        .andExpect(status().isCreated()).andReturn();
    String sceneId = M.readTree(s.getResponse().getContentAsString()).path("id").asText();
    return new Ctx(token, userId, projectId, sceneId);
  }

  static void deleteProject(MockMvc mvc, Ctx ctx) throws Exception {
    mvc.perform(delete("/api/v1/projects/" + ctx.projectId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isNoContent());
  }

  static String createRun(MockMvc mvc, Ctx ctx, String prompt) throws Exception {
    MvcResult created = mvc.perform(post("/api/v1/scenes/" + ctx.sceneId() + "/agent-runs")
            .header("Authorization", "Bearer " + ctx.token())
            .contentType("application/json")
            .content("{\"prompt\":\"" + prompt + "\"}"))
        .andExpect(status().isAccepted()).andReturn();
    return M.readTree(created.getResponse().getContentAsString()).path("id").asText();
  }

  static JsonNode getRun(MockMvc mvc, Ctx ctx, String runId) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/agent-runs/" + runId)
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  static JsonNode getTools(MockMvc mvc, Ctx ctx, String runId) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/agent-runs/" + runId + "/tools")
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }

  /** Polls GET until the run reaches a terminal status (or the timeout expires). */
  static JsonNode pollUntilTerminal(MockMvc mvc, Ctx ctx, String runId, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (true) {
      JsonNode body = getRun(mvc, ctx, runId);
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

  /** Polls until the run's toolCallCount reaches at least {@code n} (or the timeout expires). */
  static void pollUntilToolCalls(MockMvc mvc, Ctx ctx, String runId, int n, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (true) {
      if (getRun(mvc, ctx, runId).path("toolCallCount").asInt() >= n) return;
      if (System.currentTimeMillis() > deadline) {
        fail("run " + runId + " did not reach " + n + " tool calls within " + timeoutMs + "ms");
      }
      Thread.sleep(200);
    }
  }
}

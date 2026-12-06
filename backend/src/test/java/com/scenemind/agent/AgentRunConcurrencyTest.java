package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.agent.AgentLlmClient.Decision;
import com.scenemind.auth.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Primary;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.scenemind.agent.AgentRunTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * One run per scene at a time, and no deleting a scene/project out from
 * under a live run (see docs/agent-runs.md).
 *
 * <p>Model stubbed: the first model turn of a run blocks on a latch, so
 * the run sits in RUNNING deterministically while the test posts a second
 * run or attempts a delete. The MCP side stays real. Not
 * {@code @Transactional}: the run executes on its own thread and needs
 * committed setup data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentRunConcurrencyTest {
  private static final ObjectMapper M = new ObjectMapper();

  /** The stub model: the first turn of a run blocks until the test releases it, then DONE. */
  static final class StubAgentLlmClient implements AgentLlmClient {
    static volatile CountDownLatch blockLatch = new CountDownLatch(1);
    static final AtomicInteger turns = new AtomicInteger();

    @Override
    public Decision nextTurn(LlmRequest request) {
      if (turns.incrementAndGet() == 1) {
        try {
          blockLatch.await(10, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
          Thread.currentThread().interrupt();
        }
      }
      return new Decision.Done("stub done");
    }
  }

  @TestConfiguration
  static class StubLlmConfig {
    @Bean
    @Primary
    AgentLlmClient stubLlm() {
      return new StubAgentLlmClient();
    }
  }

  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @Autowired AgentProperties props;
  @LocalServerPort int port;

  private Ctx ctx;

  @BeforeEach
  void setup() throws Exception {
    props.setMcpBaseUrl("http://[::1]:" + port);
    ctx = setupScene(mvc, "agentconc");
    StubAgentLlmClient.blockLatch = new CountDownLatch(1);
    StubAgentLlmClient.turns.set(0);
  }

  @AfterEach
  void teardown() {
    // Release a blocked run (if any), let it finish, then remove the
    // fixture. Every step is best-effort: a test may already have deleted
    // the scene/project, in which case there is nothing left to wait on.
    StubAgentLlmClient.blockLatch.countDown();
    if (ctx != null) {
      if (lastRunId != null) {
        try { pollUntilTerminal(mvc, ctx, lastRunId, 15_000); } catch (Throwable ignored) { /* gone or already terminal */ }
      }
      try { deleteProject(mvc, ctx); } catch (Throwable ignored) { /* already gone */ }
      try { users.deleteById(UUID.fromString(ctx.userId())); } catch (Exception ignored) { /* already gone */ }
    }
  }

  private String lastRunId;

  @Test
  void secondRunWhileFirstIsRunningReturns409() throws Exception {
    String firstRunId = createRun(mvc, ctx, "first run");
    lastRunId = firstRunId;
    pollUntilRunning(firstRunId, 15_000);

    MvcResult blocked = mvc.perform(post("/api/v1/scenes/" + ctx.sceneId() + "/agent-runs")
            .header("Authorization", "Bearer " + ctx.token())
            .contentType("application/json")
            .content("{\"prompt\":\"second run\"}"))
        .andExpect(status().isConflict()).andReturn();
    JsonNode body = M.readTree(blocked.getResponse().getContentAsString());
    assertEquals("ACTIVE_AGENT_RUN", body.path("code").asText());
    assertEquals(firstRunId, body.path("runId").asText(), "the 409 must name the blocking run");
    assertEquals(ctx.sceneId(), body.path("sceneId").asText());

    // The first run is untouched by the rejected create.
    assertEquals("RUNNING", getRun(mvc, ctx, firstRunId).path("status").asText());

    StubAgentLlmClient.blockLatch.countDown();
    JsonNode terminal = pollUntilTerminal(mvc, ctx, firstRunId, 30_000);
    assertEquals("COMPLETED", terminal.path("status").asText(), "the first run finishes normally: " + terminal);
  }

  @Test
  void newRunAllowedAfterPreviousRunFinishes() throws Exception {
    String firstRunId = createRun(mvc, ctx, "first run");
    lastRunId = firstRunId;
    pollUntilRunning(firstRunId, 15_000);
    StubAgentLlmClient.blockLatch.countDown();
    JsonNode terminal = pollUntilTerminal(mvc, ctx, firstRunId, 30_000);
    assertEquals("COMPLETED", terminal.path("status").asText());

    String secondRunId = createRun(mvc, ctx, "second run");
    lastRunId = secondRunId;
    JsonNode secondTerminal = pollUntilTerminal(mvc, ctx, secondRunId, 30_000);
    assertEquals("COMPLETED", secondTerminal.path("status").asText(),
        "a new run is accepted once the previous one is terminal: " + secondTerminal);
  }

  @Test
  void deleteSceneDuringActiveRunReturns409() throws Exception {
    String runId = createRun(mvc, ctx, "run guarding its scene");
    lastRunId = runId;
    pollUntilRunning(runId, 15_000);

    MvcResult blocked = mvc.perform(delete("/api/v1/projects/" + ctx.projectId()
            + "/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isConflict()).andReturn();
    JsonNode body = M.readTree(blocked.getResponse().getContentAsString());
    assertEquals("ACTIVE_AGENT_RUN", body.path("code").asText());
    assertEquals(runId, body.path("runId").asText());
    assertEquals(ctx.sceneId(), body.path("sceneId").asText());

    StubAgentLlmClient.blockLatch.countDown();
    pollUntilTerminal(mvc, ctx, runId, 30_000);
    mvc.perform(delete("/api/v1/projects/" + ctx.projectId() + "/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isNoContent());
    lastRunId = null; // scene (and its run row) is gone; teardown must not wait on it
  }

  @Test
  void deleteProjectDuringActiveRunReturns409() throws Exception {
    String runId = createRun(mvc, ctx, "run guarding its project");
    lastRunId = runId;
    pollUntilRunning(runId, 15_000);

    MvcResult blocked = mvc.perform(delete("/api/v1/projects/" + ctx.projectId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isConflict()).andReturn();
    JsonNode body = M.readTree(blocked.getResponse().getContentAsString());
    assertEquals("ACTIVE_AGENT_RUN", body.path("code").asText());
    assertEquals(runId, body.path("runId").asText());
    assertEquals(ctx.sceneId(), body.path("sceneId").asText());

    StubAgentLlmClient.blockLatch.countDown();
    pollUntilTerminal(mvc, ctx, runId, 30_000);
    mvc.perform(delete("/api/v1/projects/" + ctx.projectId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isNoContent());
    lastRunId = null; // project (and its run row) is gone; teardown must not wait on it
  }

  /** Polls GET until the run reaches RUNNING (or the timeout expires). */
  private void pollUntilRunning(String runId, long timeoutMs) throws Exception {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (true) {
      String status = getRun(mvc, ctx, runId).path("status").asText();
      if ("RUNNING".equals(status)) return;
      if (System.currentTimeMillis() > deadline) {
        fail("run " + runId + " did not reach RUNNING within " + timeoutMs + "ms; last: " + status);
      }
      Thread.sleep(100);
    }
  }
}

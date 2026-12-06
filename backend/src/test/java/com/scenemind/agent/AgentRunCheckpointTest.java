package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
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

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.UUID;
import java.util.function.Function;

import static com.scenemind.agent.AgentRunTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Checkpoints written around agent runs (see docs/agent-runs.md):
 * a pre-run checkpoint before the model is consulted, and a post-run
 * checkpoint after a COMPLETED run — both visible as {@code scene_versions}
 * rows and revision bumps. Also proves the agent-direction of the
 * active-run guard end to end: the run's own MCP tool calls succeed while
 * its own run is active (the pre-run checkpoint itself runs as the agent).
 *
 * <p>Model stubbed (no Ollama calls); the MCP side stays real.
 * Not {@code @Transactional}: the async run executes on its own thread
 * and needs committed setup data.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentRunCheckpointTest {
  private static final ObjectMapper M = new ObjectMapper();

  /** The stub model: each test installs a scripted handler. */
  static final class StubAgentLlmClient implements AgentLlmClient {
    static volatile Function<LlmRequest, Decision> handler =
        req -> new Decision.Done("stub done");

    @Override
    public Decision nextTurn(LlmRequest request) {
      return handler.apply(request);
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
    ctx = setupScene(mvc, "agentckpt");
    StubAgentLlmClient.handler = req -> new Decision.Done("stub done");
  }

  @AfterEach
  void teardown() throws Exception {
    StubAgentLlmClient.handler = req -> new Decision.Done("stub done");
    if (ctx != null) {
      try { deleteProject(mvc, ctx); } catch (Exception ignored) { /* already gone */ }
      users.deleteById(UUID.fromString(ctx.userId()));
    }
  }

  @Test
  void completedRunWritesPreAndPostCheckpoints() throws Exception {
    // Script: build a room, add a sofa, then DONE. Revisions are
    // deterministic: create 0 → pre-run checkpoint 1 → room 2 → sofa 3
    // → post-run checkpoint 4. The agent's own tool calls must succeed
    // while its run is active (guard bypass, not a 409).
    Deque<Function<AgentLlmClient.LlmRequest, AgentLlmClient.Decision>> script = new ArrayDeque<>();
    script.add(req -> {
      ObjectNode args = M.createObjectNode();
      args.put("sceneId", req.sceneId().toString());
      args.put("width", 6); args.put("depth", 5); args.put("height", 2.7);
      args.put("wallThickness", 0.15);
      args.put("expectedRevision", 1); // after the pre-run checkpoint
      return new Decision.CallTool("create_room", args);
    });
    script.add(req -> {
      ObjectNode args = M.createObjectNode();
      args.put("sceneId", req.sceneId().toString());
      args.put("assetId", "sofa");
      args.put("name", "Sofa");
      args.set("position", M.createArrayNode().add(0).add(0.425).add(0));
      args.put("expectedRevision", 2); // after create_room
      return new Decision.CallTool("add_object", args);
    });
    script.add(req -> new Decision.Done("living room built"));
    StubAgentLlmClient.handler = req -> {
      Function<AgentLlmClient.LlmRequest, AgentLlmClient.Decision> next = script.poll();
      return next == null ? new Decision.Done("stub finished") : next.apply(req);
    };

    String runId = createRun(mvc, ctx, "build a living room");
    JsonNode terminal = pollUntilTerminal(mvc, ctx, runId, 30_000);
    assertEquals("COMPLETED", terminal.path("status").asText(), "run terminal state: " + terminal);
    assertEquals(3, terminal.path("toolCallCount").asInt(), "room + sofa + validate_layout");

    JsonNode tools = getTools(mvc, ctx, runId);
    assertEquals("create_room", tools.get(0).path("toolName").asText());
    assertEquals("OK", tools.get(0).path("status").asText());
    assertEquals("add_object", tools.get(1).path("toolName").asText());
    assertEquals("OK", tools.get(1).path("status").asText());
    assertEquals("validate_layout", tools.get(2).path("toolName").asText());
    assertEquals("OK", tools.get(2).path("status").asText());

    // Scene: room (5 objects) + sofa, at revision 4.
    MvcResult scene = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode sceneBody = M.readTree(scene.getResponse().getContentAsString());
    assertEquals(4, sceneBody.path("revision").asInt());
    assertEquals(6, sceneBody.path("state").path("objects").size());

    // Versions: create 0, pre-run checkpoint 1, room 2, sofa 3, post-run checkpoint 4.
    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId() + "/versions")
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode versions = M.readTree(listed.getResponse().getContentAsString());
    assertEquals(5, versions.size());
    assertEquals(4, versions.get(0).path("revision").asInt());
    assertEquals(3, versions.get(1).path("revision").asInt());
    assertEquals(2, versions.get(2).path("revision").asInt());
    assertEquals(1, versions.get(3).path("revision").asInt());
    assertEquals(0, versions.get(4).path("revision").asInt());
  }

  @Test
  void failedRunWritesOnlyPreRunCheckpoint() throws Exception {
    // The stub reports Ollama reachable at the pre-run probe (the default
    // reachabilityError), then the first model call fails: FAILED, 0 tool
    // calls, but the pre-run checkpoint was still written (rev 0 → 1).
    // This is the residual case the probe cannot cover — Ollama (or the
    // model) failing after the probe. A run whose probe itself fails
    // never writes the checkpoint; see AgentRunApiTest
    // ollamaDownRunLeavesRevisionUnchanged.
    StubAgentLlmClient.handler = req -> {
      throw new AgentLlmClient.LlmUnavailableException("Ollama is unavailable (test stub)");
    };

    String runId = createRun(mvc, ctx, "build a living room");
    JsonNode terminal = pollUntilTerminal(mvc, ctx, runId, 30_000);
    assertEquals("FAILED", terminal.path("status").asText());
    assertTrue(terminal.path("error").asText().startsWith("Ollama is unavailable"),
        "error must name Ollama clearly, got: " + terminal.path("error").asText());
    assertEquals(0, terminal.path("toolCallCount").asInt());

    MvcResult scene = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode sceneBody = M.readTree(scene.getResponse().getContentAsString());
    assertEquals(1, sceneBody.path("revision").asInt(), "only the pre-run checkpoint bumped the revision");
    assertEquals(0, sceneBody.path("state").path("objects").size(), "a failed run changed nothing");

    MvcResult listed = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId() + "/versions")
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode versions = M.readTree(listed.getResponse().getContentAsString());
    assertEquals(2, versions.size(), "create + pre-run checkpoint only, no post-run checkpoint on FAILED");
    assertEquals(1, versions.get(0).path("revision").asInt());
    assertEquals(0, versions.get(1).path("revision").asInt());
  }
}

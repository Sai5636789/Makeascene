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
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static com.scenemind.agent.AgentRunTestSupport.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Orchestrator behavior with the model stubbed (no Ollama calls — Ollama
 * is absent in this VM). The stub is a {@code @Primary} {@link AgentLlmClient}
 * whose behavior each test scripts; the MCP side stays real (the run's
 * client talks to this test server over Streamable HTTP).
 *
 * <p>max-tool-calls is 3 in this class so the limit test runs fast.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "scenemind.agent.max-tool-calls=3")
@AutoConfigureMockMvc
@ActiveProfiles("test")
class AgentRunOrchestratorTest {
  private static final ObjectMapper M = new ObjectMapper();

  /** The stub model: each test installs a handler; default answers DONE. */
  static final class StubAgentLlmClient implements AgentLlmClient {
    static volatile Function<LlmRequest, Decision> handler =
        req -> new Decision.Done("stub done");
    static volatile CountDownLatch blockLatch = new CountDownLatch(1);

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
    ctx = setupScene(mvc, "agentorch");
    StubAgentLlmClient.handler = req -> new Decision.Done("stub done");
    StubAgentLlmClient.blockLatch = new CountDownLatch(1);
  }

  @AfterEach
  void teardown() throws Exception {
    StubAgentLlmClient.blockLatch.countDown(); // release a blocked stub turn, if any
    StubAgentLlmClient.handler = req -> new Decision.Done("stub done");
    if (ctx != null) {
      try { deleteProject(mvc, ctx); } catch (Exception ignored) { /* already gone */ }
      users.deleteById(UUID.fromString(ctx.userId()));
    }
  }

  @Test
  void executionStopsAtMaxToolCalls() throws Exception {
    // The model keeps emitting valid calls forever; the run must stop at 3.
    StubAgentLlmClient.handler = req -> {
      ObjectNode args = M.createObjectNode();
      args.put("query", "sofa");
      return new Decision.CallTool("search_assets", args);
    };
    String runId = createRun(mvc, ctx, "keep searching for sofas forever");

    JsonNode terminal = pollUntilTerminal(mvc, ctx, runId, 30_000);
    assertEquals("PARTIALLY_COMPLETED", terminal.path("status").asText());
    assertEquals(3, terminal.path("toolCallCount").asInt());
    assertTrue(terminal.path("summary").asText().contains("max-tool-calls limit"),
        "summary must name the limit: " + terminal.path("summary").asText());

    JsonNode tools = getTools(mvc, ctx, runId);
    assertEquals(3, tools.size(), "exactly max-tool-calls attempts persisted");
    for (JsonNode t : tools) {
      assertEquals("search_assets", t.path("toolName").asText());
      assertEquals("OK", t.path("status").asText());
      assertTrue(t.path("arguments").isObject(), "arguments stored as a JSON object");
      assertTrue(t.path("result").isObject(), "result stored as a JSON object");
      assertTrue(t.path("durationMs").asLong() >= 0);
    }
  }

  @Test
  void invalidArgumentsAndUnknownToolAreRecordedNotExecuted() throws Exception {
    Deque<Function<AgentLlmClient.LlmRequest, AgentLlmClient.Decision>> script = new ArrayDeque<>();
    script.add(req -> {
      ObjectNode args = M.createObjectNode();
      args.put("sceneId", req.sceneId().toString());
      args.put("name", "Bad Sofa"); // missing required position + expectedRevision
      return new Decision.CallTool("add_object", args);
    });
    script.add(req -> new Decision.CallTool("no_such_tool", M.createObjectNode()));
    script.add(req -> new Decision.Done("stub finished"));
    StubAgentLlmClient.handler = req -> {
      Function<AgentLlmClient.LlmRequest, AgentLlmClient.Decision> next = script.poll();
      return next == null ? new Decision.Done("stub finished") : next.apply(req);
    };

    String runId = createRun(mvc, ctx, "add a bad sofa");
    JsonNode terminal = pollUntilTerminal(mvc, ctx, runId, 30_000);
    assertEquals("COMPLETED", terminal.path("status").asText(),
        "the run completes once the model stops proposing bad calls: " + terminal);
    assertEquals(3, terminal.path("toolCallCount").asInt());

    JsonNode tools = getTools(mvc, ctx, runId);
    assertEquals(3, tools.size());
    assertEquals("add_object", tools.get(0).path("toolName").asText());
    assertEquals("ERROR", tools.get(0).path("status").asText());
    assertTrue(tools.get(0).path("error").asText().contains("Missing required argument"),
        tools.get(0).path("error").asText());
    assertEquals("no_such_tool", tools.get(1).path("toolName").asText());
    assertEquals("ERROR", tools.get(1).path("status").asText());
    assertTrue(tools.get(1).path("error").asText().contains("Unknown tool"));
    assertEquals("validate_layout", tools.get(2).path("toolName").asText());
    assertEquals("OK", tools.get(2).path("status").asText());

    // Nothing was executed: the scene still has no objects — but the run
    // itself wrote its pre-run checkpoint (rev 0 → 1) and its post-run
    // checkpoint (rev 1 → 2), so the revision is 2, not 0.
    MvcResult scene = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode sceneBody = M.readTree(scene.getResponse().getContentAsString());
    assertEquals(2, sceneBody.path("revision").asInt());
    assertEquals(0, sceneBody.path("state").path("objects").size());
  }

  @Test
  void cancelRunningRunPersistsToolCallsSoFar() throws Exception {
    AtomicInteger turns = new AtomicInteger();
    StubAgentLlmClient.handler = req -> {
      if (turns.incrementAndGet() == 1) {
        ObjectNode args = M.createObjectNode();
        args.put("sceneId", req.sceneId().toString());
        return new Decision.CallTool("get_scene_context", args);
      }
      try {
        // Bounded wait: the test releases this latch in @AfterEach once the
        // run is cancelled; the timeout only guards against a missed release.
        StubAgentLlmClient.blockLatch.await(10, TimeUnit.SECONDS);
      } catch (InterruptedException e) {
        Thread.currentThread().interrupt();
      }
      return new Decision.Done("stub finished late");
    };

    String runId = createRun(mvc, ctx, "a slow run to cancel");
    pollUntilToolCalls(mvc, ctx, runId, 1, 15_000);

    MvcResult cancelled = mvc.perform(post("/api/v1/agent-runs/" + runId + "/cancel")
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    JsonNode cancelBody = M.readTree(cancelled.getResponse().getContentAsString());
    assertEquals("CANCELLED", cancelBody.path("status").asText());
    assertFalse(cancelBody.path("finishedAt").isNull());
    assertTrue(cancelBody.path("durationMs").asLong() >= 0);

    JsonNode run = getRun(mvc, ctx, runId);
    assertEquals("CANCELLED", run.path("status").asText());
    assertEquals(1, run.path("toolCallCount").asInt());

    JsonNode tools = getTools(mvc, ctx, runId);
    assertEquals(1, tools.size(), "the tool calls made so far are kept");
    assertEquals("get_scene_context", tools.get(0).path("toolName").asText());
    assertEquals("OK", tools.get(0).path("status").asText());

    // Let the run thread finish its post-cancel step (it answers DONE once
    // released, runs one final validate_layout and closes its MCP client)
    // BEFORE the project is deleted: the thread needs the scene to still
    // exist, and its client must be closed before the test server shuts
    // down, or Tomcat's graceful shutdown waits out its 30s grace period
    // on the leftover MCP stream.
    StubAgentLlmClient.blockLatch.countDown();
    pollUntilToolCalls(mvc, ctx, runId, 2, 10_000);
  }
}

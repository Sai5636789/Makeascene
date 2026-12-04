package com.scenemind.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.agent.AgentProperties;
import com.scenemind.auth.UserRepository;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaders;
import org.springframework.messaging.simp.stomp.StompSession;
import org.springframework.messaging.simp.stomp.StompSessionHandlerAdapter;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.socket.client.standard.StandardWebSocketClient;
import org.springframework.web.socket.messaging.WebSocketStompClient;

import java.lang.reflect.Type;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Real-time events end to end: a real STOMP client over a real WebSocket
 * connects to the random-port server, subscribes, and receives the events
 * that REST mutations and agent runs produce — delivered via Redis Pub/Sub
 * (the only path from a committed mutation to a STOMP client).
 *
 * <p>Not {@code @Transactional}: events are published after commit, so the
 * setup data must be committed for delivery to happen. Each test creates
 * its own user/project/scene and deletes the project afterwards.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class SceneEventTest {
  private static final ObjectMapper M = new ObjectMapper();

  @Autowired MockMvc mvc;
  @Autowired UserRepository users;
  @Autowired AgentProperties props;
  @Autowired SceneEventPublisher publisher;
  @LocalServerPort int port;

  private String token;
  private String userId;
  private String projectId;
  private String sceneId;

  @BeforeEach
  void setup() throws Exception {
    // The async run's MCP client must reach THIS test server (random port).
    props.setMcpBaseUrl("http://[::1]:" + port);
    String email = "realtime-" + UUID.randomUUID() + "@test.local";
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
            .contentType("application/json")
            .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Test\"}"))
        .andExpect(status().isCreated()).andReturn();
    JsonNode reg = M.readTree(r.getResponse().getContentAsString());
    token = reg.path("token").asText();
    userId = reg.path("userId").asText();
    MvcResult p = mvc.perform(post("/api/v1/projects")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Realtime Studio\"}"))
        .andExpect(status().isCreated()).andReturn();
    projectId = M.readTree(p.getResponse().getContentAsString()).path("id").asText();
    MvcResult s = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"Realtime Scene\"}"))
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
  void sceneMutationEmitsObjectEventsOnSceneTopic() throws Exception {
    RecordingHandler handler = new RecordingHandler();
    StompSession session = connect(token, handler);
    try {
      session.subscribe("/topic/projects/" + projectId + "/scene-events", handler);
      session.subscribe("/topic/projects/" + projectId + "/validation-events", handler);
      Thread.sleep(300); // let the subscriptions register before mutating

      // POST object -> OBJECT_ADDED, revision 1, on the scene topic
      MvcResult added = mvc.perform(post("/api/v1/scenes/" + sceneId + "/objects")
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{\"expectedRevision\":0,\"object\":{\"name\":\"Sofa\",\"type\":\"asset\","
                  + "\"assetId\":\"sofa\",\"position\":[0,0.425,0]}}"))
          .andExpect(status().isCreated()).andReturn();
      String objectId = M.readTree(added.getResponse().getContentAsString())
          .path("object").path("id").asText();
      JsonNode addedEvent = waitFor(handler.received,
          e -> "OBJECT_ADDED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(addedEvent, "OBJECT_ADDED was not delivered; received: " + handler.received);
      assertEquals("/topic/projects/" + projectId + "/scene-events",
          addedEvent.path("frameDestination").asText());
      assertEquals(projectId, addedEvent.path("projectId").asText());
      assertEquals(sceneId, addedEvent.path("sceneId").asText());
      assertEquals(objectId, addedEvent.path("objectId").asText());
      assertEquals(1, addedEvent.path("revision").asInt());
      assertEquals("Sofa", addedEvent.path("payload").path("name").asText());
      assertFalse(addedEvent.path("eventId").asText().isBlank());
      assertFalse(addedEvent.path("timestamp").asText().isBlank());

      // PATCH -> OBJECT_UPDATED, revision 2
      mvc.perform(patch("/api/v1/scenes/" + sceneId + "/objects/" + objectId)
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{\"expectedRevision\":1,\"position\":[1,0.425,1]}"))
          .andExpect(status().isOk());
      JsonNode updatedEvent = waitFor(handler.received,
          e -> "OBJECT_UPDATED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(updatedEvent, "OBJECT_UPDATED was not delivered");
      assertEquals(2, updatedEvent.path("revision").asInt());
      assertEquals(objectId, updatedEvent.path("objectId").asText());

      // DELETE -> OBJECT_REMOVED, revision 3
      mvc.perform(delete("/api/v1/scenes/" + sceneId + "/objects/" + objectId)
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{\"expectedRevision\":2}"))
          .andExpect(status().isOk());
      JsonNode removedEvent = waitFor(handler.received,
          e -> "OBJECT_REMOVED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(removedEvent, "OBJECT_REMOVED was not delivered");
      assertEquals(3, removedEvent.path("revision").asInt());
      assertEquals(objectId, removedEvent.path("objectId").asText());

      // POST validate -> VALIDATION_COMPLETED on the validation topic
      mvc.perform(post("/api/v1/scenes/" + sceneId + "/validate")
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{}"))
          .andExpect(status().isOk());
      JsonNode validationEvent = waitFor(handler.received,
          e -> "VALIDATION_COMPLETED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(validationEvent, "VALIDATION_COMPLETED was not delivered");
      assertEquals("/topic/projects/" + projectId + "/validation-events",
          validationEvent.path("frameDestination").asText());
      assertEquals("VALID", validationEvent.path("payload").path("status").asText());
      assertEquals(3, validationEvent.path("revision").asInt());

      // PUT full document -> SCENE_UPDATED and SCENE_SAVED, revision 4
      JsonNode doc = getSceneState();
      MvcResult saved = mvc.perform(put("/api/v1/projects/" + projectId + "/scenes/" + sceneId)
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content(M.writeValueAsString(doc)))
          .andExpect(status().isOk()).andReturn();
      assertEquals(4, M.readTree(saved.getResponse().getContentAsString()).path("revision").asInt());
      JsonNode sceneUpdated = waitFor(handler.received,
          e -> "SCENE_UPDATED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(sceneUpdated, "SCENE_UPDATED was not delivered");
      assertEquals(4, sceneUpdated.path("revision").asInt());
      JsonNode sceneSaved = waitFor(handler.received,
          e -> "SCENE_SAVED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(sceneSaved, "SCENE_SAVED was not delivered");
      assertEquals(4, sceneSaved.path("revision").asInt());
    } finally {
      session.disconnect();
    }
  }

  @Test
  void agentRunEmitsStartedThenFailedWithOllamaDown() throws Exception {
    RecordingHandler handler = new RecordingHandler();
    StompSession session = connect(token, handler);
    try {
      session.subscribe("/topic/projects/" + projectId + "/agent-events", handler);
      Thread.sleep(300);

      MvcResult created = mvc.perform(post("/api/v1/scenes/" + sceneId + "/agent-runs")
              .header("Authorization", "Bearer " + token)
              .contentType("application/json")
              .content("{\"prompt\":\"Build a living room with a sofa\"}"))
          .andExpect(status().isAccepted()).andReturn();
      String runId = M.readTree(created.getResponse().getContentAsString()).path("id").asText();

      JsonNode started = waitFor(handler.received,
          e -> "AGENT_STARTED".equals(e.path("eventType").asText()), 10_000);
      assertNotNull(started, "AGENT_STARTED was not delivered; received: " + handler.received);
      assertEquals(runId, started.path("runId").asText());
      assertEquals("/topic/projects/" + projectId + "/agent-events",
          started.path("frameDestination").asText());
      assertEquals(sceneId, started.path("sceneId").asText());

      JsonNode failed = waitFor(handler.received,
          e -> "AGENT_FAILED".equals(e.path("eventType").asText()), 30_000);
      assertNotNull(failed, "AGENT_FAILED was not delivered; received: " + handler.received);
      assertEquals(runId, failed.path("runId").asText());
      assertTrue(failed.path("payload").path("error").asText().startsWith("Ollama is unavailable"),
          "AGENT_FAILED payload must carry the real Ollama error, got: "
              + failed.path("payload").path("error").asText());
      // STARTED arrived before FAILED.
      assertTrue(handler.received.indexOf(started) < handler.received.indexOf(failed));
    } finally {
      session.disconnect();
    }
  }

  @Test
  void redisPublishReceiveRoundTripAndDedup() throws Exception {
    RecordingHandler handler = new RecordingHandler();
    StompSession session = connect(token, handler);
    try {
      session.subscribe("/topic/projects/" + projectId + "/scene-events", handler);
      Thread.sleep(300);

      // One synthetic event published twice with the SAME event id: the
      // Redis listener must forward it exactly once (dedup by eventId).
      ObjectNode payload = M.createObjectNode().put("revision", 42);
      SceneEvent event = SceneEvent.create(SceneEventType.SCENE_SAVED,
          UUID.fromString(projectId), UUID.fromString(sceneId), null, null, 42, payload);
      publisher.publish(event);
      publisher.publish(event);
      JsonNode delivered = waitFor(handler.received,
          e -> "SCENE_SAVED".equals(e.path("eventType").asText())
              && event.eventId().toString().equals(e.path("eventId").asText()), 10_000);
      assertNotNull(delivered, "event published to Redis was not delivered to STOMP");
      assertEquals(42, delivered.path("revision").asInt());
      Thread.sleep(1500); // give a duplicate a chance to arrive
      long count = handler.received.stream()
          .filter(e -> event.eventId().toString().equals(e.path("eventId").asText()))
          .count();
      assertEquals(1, count, "duplicate event id must be delivered exactly once, got " + count);
    } finally {
      session.disconnect();
    }
  }

  @Test
  void nonOwnerSubscriptionRejectedAndNoEventsLeak() throws Exception {
    Registered other = register("realtime-other-");
    try {
      RecordingHandler otherHandler = new RecordingHandler();
      StompSession otherSession = connect(other.token(), otherHandler);
      try {
        otherHandler.received.clear();
        otherSession.subscribe("/user/queue/errors", otherHandler);
        Thread.sleep(300);
        // Non-owner subscribes to the owner's scene topic: must be rejected.
        otherSession.subscribe("/topic/projects/" + projectId + "/scene-events", otherHandler);
        JsonNode error = waitFor(otherHandler.received,
            e -> "FORBIDDEN".equals(e.path("code").asText()), 10_000);
        assertNotNull(error, "rejection error was not sent to /user/queue/errors; "
            + "received: " + otherHandler.received + " errors: " + otherHandler.errors);
        assertEquals("/topic/projects/" + projectId + "/scene-events",
            error.path("destination").asText());

        // Owner mutates; the non-owner must receive no scene event.
        mvc.perform(post("/api/v1/scenes/" + sceneId + "/objects")
                .header("Authorization", "Bearer " + token).contentType("application/json")
                .content("{\"expectedRevision\":0,\"object\":{\"name\":\"Sofa\",\"type\":\"asset\","
                    + "\"assetId\":\"sofa\",\"position\":[0,0.425,0]}}"))
            .andExpect(status().isCreated());
        Thread.sleep(2000);
        assertTrue(otherHandler.received.stream()
                .noneMatch(e -> "OBJECT_ADDED".equals(e.path("eventType").asText())),
            "non-owner received a scene event: " + otherHandler.received);
      } finally {
        otherSession.disconnect();
      }
      // Non-owner REST access still 404s.
      mvc.perform(get("/api/v1/scenes/" + sceneId)
              .header("Authorization", "Bearer " + other.token()))
          .andExpect(status().isNotFound());
    } finally {
      users.deleteById(UUID.fromString(other.userId()));
    }
  }

  @Test
  void failedMutationEmitsNoEvent() throws Exception {
    RecordingHandler handler = new RecordingHandler();
    StompSession session = connect(token, handler);
    try {
      session.subscribe("/topic/projects/" + projectId + "/scene-events", handler);
      Thread.sleep(300);
      // Stale revision -> 409: the transaction rolls back, no event may emit.
      mvc.perform(post("/api/v1/scenes/" + sceneId + "/objects")
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{\"expectedRevision\":99,\"object\":{\"name\":\"Sofa\",\"type\":\"asset\","
                  + "\"assetId\":\"sofa\",\"position\":[0,0.425,0]}}"))
          .andExpect(status().isConflict());
      // Invalid object -> 400, likewise no event.
      mvc.perform(post("/api/v1/scenes/" + sceneId + "/objects")
              .header("Authorization", "Bearer " + token).contentType("application/json")
              .content("{\"expectedRevision\":0,\"object\":{\"name\":\"X\",\"type\":\"asset\","
                  + "\"assetId\":\"nope\",\"position\":[0,0.5,0]}}"))
          .andExpect(status().isBadRequest());
      Thread.sleep(2000);
      assertTrue(handler.received.isEmpty(),
          "failed mutations must emit no events, got: " + handler.received);
    } finally {
      session.disconnect();
    }
  }

  // ---- helpers ----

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

  private JsonNode getSceneState() throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + sceneId)
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString()).path("state");
  }

  private StompSession connect(String jwt, RecordingHandler handler) throws Exception {
    WebSocketStompClient client = new WebSocketStompClient(new StandardWebSocketClient());
    StompHeaders headers = new StompHeaders();
    headers.add("Authorization", "Bearer " + jwt);
    return client.connectAsync("ws://[::1]:" + port + "/ws",
            (org.springframework.web.socket.WebSocketHttpHeaders) null, headers, handler)
        .get(10, TimeUnit.SECONDS);
  }

  /** Polls a list until an element matches, or returns null after the timeout. */
  private static JsonNode waitFor(List<JsonNode> list, Predicate<JsonNode> match, long timeoutMs)
      throws InterruptedException {
    long deadline = System.currentTimeMillis() + timeoutMs;
    while (System.currentTimeMillis() < deadline) {
      for (JsonNode node : list) {
        if (match.test(node)) return node;
      }
      Thread.sleep(100);
    }
    return null;
  }

  /** Records every MESSAGE frame (as parsed JSON, tagged with its destination) and every ERROR. */
  private static class RecordingHandler extends StompSessionHandlerAdapter {
    final List<JsonNode> received = new CopyOnWriteArrayList<>();
    final List<String> errors = new CopyOnWriteArrayList<>();

    @Override
    public void afterConnected(StompSession session, StompHeaders connectedHeaders) {
    }

    @Override
    public Type getPayloadType(StompHeaders headers) {
      return byte[].class;
    }

    @Override
    public void handleFrame(StompHeaders headers, Object payload) {
      try {
        String text;
        if (payload instanceof byte[] bytes) {
          text = new String(bytes, StandardCharsets.UTF_8);
        } else if (payload instanceof String s) {
          text = s;
        } else {
          text = M.writeValueAsString(payload);
        }
        JsonNode node = M.readTree(text);
        if (node.isObject()) {
          ObjectNode tagged = (ObjectNode) node;
          if (headers.getDestination() != null) tagged.put("frameDestination", headers.getDestination());
          received.add(tagged);
        }
      } catch (Exception e) {
        errors.add("unparsable frame: " + e);
      }
    }

    @Override
    public void handleException(StompSession session, StompCommand command,
                                StompHeaders headers, byte[] payload, Throwable exception) {
      errors.add(command + ": " + new String(payload, StandardCharsets.UTF_8));
    }

    @Override
    public void handleTransportError(StompSession session, Throwable exception) {
      errors.add("transport: " + exception);
    }
  }
}

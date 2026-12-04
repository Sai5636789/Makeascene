package com.scenemind.realtime;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.time.Instant;
import java.util.UUID;

/**
 * The wire envelope for every real-time event (see docs/websocket-events.md).
 * Exactly one envelope shape is used on every topic and on the Redis channel:
 *
 * <pre>
 * {
 *   "eventId": "uuid", "eventType": "OBJECT_ADDED",
 *   "projectId": "uuid", "sceneId": "uuid",
 *   "runId": "uuid|null", "objectId": "uuid|null",
 *   "revision": 3, "timestamp": "2026-11-30T09:00:00.123Z",
 *   "payload": { ... }
 * }
 * </pre>
 *
 * <p>{@code revision} is the scene revision <em>after</em> the mutation the
 * event describes (0 for agent events when the scene revision cannot be
 * resolved). {@code payload} is always a JSON object; its shape depends on
 * {@code eventType} and is documented per type in docs/websocket-events.md.
 *
 * <p>Events are published only after the database transaction that caused
 * them commits (see {@link SceneEventPublisher}); a rolled-back mutation
 * never emits. PostgreSQL stays the source of truth — events are
 * notifications, never a durable store.
 */
public record SceneEvent(
    UUID eventId,
    SceneEventType eventType,
    UUID projectId,
    UUID sceneId,
    UUID runId,
    UUID objectId,
    int revision,
    Instant timestamp,
    JsonNode payload) {

  private static final ObjectMapper MAPPER = new ObjectMapper();

  /** Creates an event with a fresh id and the current timestamp. */
  public static SceneEvent create(SceneEventType eventType, UUID projectId, UUID sceneId,
                                  UUID runId, UUID objectId, int revision, JsonNode payload) {
    return new SceneEvent(UUID.randomUUID(), eventType, projectId, sceneId, runId, objectId,
        revision, Instant.now(), payload == null ? MAPPER.createObjectNode() : payload);
  }

  /** Builds a mutable payload object for callers that assemble fields. */
  public static ObjectNode newPayload() {
    return MAPPER.createObjectNode();
  }

  /**
   * The STOMP topic an event of this type is delivered on.
   * Agent/tool events → agent-events, validation → validation-events,
   * scene/object/version events → scene-events.
   */
  public static String topicFor(SceneEventType eventType, UUID projectId) {
    String base = "/topic/projects/" + projectId;
    if (eventType.isAgentEvent() || eventType.isToolEvent()) return base + "/agent-events";
    if (eventType == SceneEventType.VALIDATION_COMPLETED) return base + "/validation-events";
    return base + "/scene-events";
  }

  /** The STOMP topic for this event instance. */
  public String topic() {
    return topicFor(eventType, projectId);
  }
}

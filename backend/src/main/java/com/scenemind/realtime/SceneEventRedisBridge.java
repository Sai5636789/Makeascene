package com.scenemind.realtime;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.Message;
import org.springframework.data.redis.connection.MessageListener;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.messaging.simp.SimpMessagingTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * Redis Pub/Sub bridge for scene events — the only path from a committed
 * database mutation to a STOMP client.
 *
 * <p><b>Publish:</b> {@link #publishToRedis(SceneEvent)} serializes the
 * envelope to JSON and publishes it on the per-project channel
 * {@code scenemind:events:{projectId}}. One channel per project keeps a
 * project's traffic isolated and lets a multi-instance deployment fan out
 * through Redis (each instance's listener forwards to its own connected
 * clients). Redis is never a durable store: no event is read back from
 * Redis for state, and losing Redis loses only live notifications — the
 * scene in PostgreSQL is still authoritative and clients reload via REST.
 *
 * <p><b>Receive:</b> this class is the {@link MessageListener} for
 * {@code scenemind:events:*}. On receipt it dedupes by {@code eventId}
 * (a seen-key with a 10-minute expiry, set atomically with
 * {@code SET NX}) and forwards the event once to its STOMP topic via
 * {@link SimpMessagingTemplate}. The dedup is <em>per instance</em>
 * (the seen-key includes this instance's id): a duplicate publish is
 * forwarded once by each instance, and — critically — one instance
 * claiming an event must not suppress delivery on another instance,
 * which is what multi-instance fan-out needs. A global seen-set would
 * break fan-out: the first instance to see an event would swallow it
 * for every other instance's clients.
 *
 * <p>Single-instance live verification is the bar for this work;
 * multi-instance fan-out is <em>not</em> verified here (Docker Compose
 * cannot run in this VM) and is noted as such in docs/websocket-events.md.
 */
@Component
public class SceneEventRedisBridge implements MessageListener {
  private static final Logger log = LoggerFactory.getLogger(SceneEventRedisBridge.class);

  /** Redis channel prefix; the full channel is this + the project id. */
  public static final String CHANNEL_PREFIX = "scenemind:events:";
  /** Seen-key prefix for dedup; the full key is this + instance id + ":" + the event id. */
  public static final String SEEN_KEY_PREFIX = "scenemind:events:seen:";
  /** How long an event id stays in the seen-set. */
  public static final Duration SEEN_TTL = Duration.ofMinutes(10);

  /** Unique per bridge instance: dedup is per instance, never global (see class Javadoc). */
  private final String instanceId = java.util.UUID.randomUUID().toString();

  private final StringRedisTemplate redis;
  private final SimpMessagingTemplate messaging;
  private final ObjectMapper mapper;

  public SceneEventRedisBridge(StringRedisTemplate redis, SimpMessagingTemplate messaging,
                               ObjectMapper mapper) {
    this.redis = redis;
    this.messaging = messaging;
    this.mapper = mapper;
  }

  /** Channel for a project: {@code scenemind:events:{projectId}}. */
  public static String channelFor(java.util.UUID projectId) {
    return CHANNEL_PREFIX + projectId;
  }

  /**
   * Publishes a committed event to its project's Redis channel. A Redis
   * failure is logged and swallowed: the mutation is already committed, so
   * failing the caller would report an error for a change that persisted.
   */
  public void publishToRedis(SceneEvent event) {
    try {
      String json = mapper.writeValueAsString(event);
      redis.convertAndSend(channelFor(event.projectId()), json);
    } catch (Exception e) {
      log.warn("scene event {} {} could not be published to Redis (mutation is committed; "
          + "live clients will miss this notification): {}", event.eventId(), event.eventType(),
          e.toString());
    }
  }

  /**
   * Receives a Redis message, dedupes by event id, and forwards it once to
   * the STOMP broker. Malformed messages are logged and dropped, never
   * allowed to kill the listener container.
   */
  @Override
  public void onMessage(Message message, byte[] pattern) {
    SceneEvent event;
    try {
      event = mapper.readValue(message.getBody(), SceneEvent.class);
    } catch (Exception e) {
      log.warn("dropping malformed scene event from Redis channel: {}", e.toString());
      return;
    }
    try {
      Boolean first = redis.opsForValue().setIfAbsent(
          SEEN_KEY_PREFIX + instanceId + ":" + event.eventId(), "1", SEEN_TTL);
      if (!Boolean.TRUE.equals(first)) {
        log.debug("dropping duplicate scene event {} {}", event.eventId(), event.eventType());
        return;
      }
    } catch (Exception e) {
      // Dedup unavailable (Redis hiccup on the read path) — forward once
      // rather than dropping a live notification.
      log.warn("scene event dedup check failed for {} {}; forwarding anyway: {}",
          event.eventId(), event.eventType(), e.toString());
    }
    messaging.convertAndSend(event.topic(), event);
  }
}

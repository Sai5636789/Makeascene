package com.scenemind.realtime;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The single entry point for publishing real-time events. Worker C
 * (checkpoints) calls this same {@link #publish(SceneEvent)} for
 * {@code VERSION_RESTORED} — keep this class and method signature stable.
 *
 * <p><b>After-commit guarantee:</b> when {@code publish} is called inside
 * an active transaction, delivery is deferred with
 * {@link TransactionSynchronizationManager} until {@code afterCommit}, so a
 * mutation that later rolls back never emits. When called outside a
 * transaction (e.g. the async agent-run thread, whose repository saves each
 * run in their own transaction), the event is delivered immediately.
 * Delivery itself goes through {@link SceneEventRedisBridge}, which
 * publishes to Redis Pub/Sub; a listener then dedupes and forwards to the
 * STOMP broker. PostgreSQL stays the source of truth — an event is a
 * notification, never a durable record, and a Redis outage is logged, not
 * allowed to fail an already-committed mutation.
 */
@Component
public class SceneEventPublisher {
  private static final Logger log = LoggerFactory.getLogger(SceneEventPublisher.class);

  private final SceneEventRedisBridge bridge;

  public SceneEventPublisher(SceneEventRedisBridge bridge) {
    this.bridge = bridge;
  }

  public void publish(SceneEvent event) {
    if (event == null) return;
    if (TransactionSynchronizationManager.isSynchronizationActive()) {
      TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
        @Override
        public void afterCommit() {
          bridge.publishToRedis(event);
        }
      });
    } else {
      bridge.publishToRedis(event);
    }
    log.debug("scene event {} {} project={} scene={} revision={}",
        event.eventId(), event.eventType(), event.projectId(), event.sceneId(), event.revision());
  }
}

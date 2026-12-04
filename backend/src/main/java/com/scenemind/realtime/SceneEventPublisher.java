package com.scenemind.realtime;

import java.util.UUID;

/**
 * COORDINATION STUB — DO NOT TREAT AS THE REAL IMPLEMENTATION.
 *
 * <p>The realtime event publisher is owned by the parallel realtime worker
 * (Worker A), who builds the real {@code SceneEventPublisher} (Redis
 * pub/sub) against exactly this API: {@code publish(SceneEvent event)}.
 * This interface exists in this branch only so the checkpoint/restore code
 * compiles and can be tested against it; at merge, replace this file with
 * Worker A's real publisher — the call site in
 * {@link com.scenemind.scenes.SceneDomainService#restoreVersion} and the
 * tests compile against this exact signature, so only this stub file (and
 * the {@code SceneEvent}/{@code SceneEventType} stubs beside it) is
 * swapped, not the callers.
 *
 * <p>Until the real publisher bean exists, the domain service injects it
 * via {@code ObjectProvider} and skips broadcasting (logged) when no bean
 * is present, so restore still works without the realtime worker's code.
 */
public interface SceneEventPublisher {
  void publish(SceneEvent event);
}

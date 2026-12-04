package com.scenemind.realtime;

import com.fasterxml.jackson.databind.JsonNode;

import java.util.UUID;

/**
 * COORDINATION STUB — DO NOT TREAT AS THE REAL IMPLEMENTATION.
 *
 * <p>Shape is exactly the coordination contract: {@code eventId},
 * {@code eventType}, {@code projectId}, {@code sceneId}, nullable
 * {@code runId}, nullable {@code objectId}, {@code revision}, ISO-8601
 * {@code timestamp}, {@code payload}. Owned by the parallel realtime
 * worker (Worker A); at merge, replace this file with Worker A's real
 * {@code SceneEvent}. Two assumptions made here that Worker A must confirm
 * at merge (both are isolated to the single publish call site in
 * {@link com.scenemind.scenes.SceneDomainService#restoreVersion}, so
 * adapting is a one-line change):
 * <ul>
 *   <li>{@code payload} is a Jackson {@link JsonNode} (a JSON object).</li>
 *   <li>{@code timestamp} is an ISO-8601 string ({@code Instant.toString()}).</li>
 * </ul>
 */
public record SceneEvent(UUID eventId, SceneEventType eventType, UUID projectId, UUID sceneId,
                         UUID runId, UUID objectId, int revision, String timestamp, JsonNode payload) {}

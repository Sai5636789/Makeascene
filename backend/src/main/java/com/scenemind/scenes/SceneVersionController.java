package com.scenemind.scenes;

import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;

import java.util.List;
import java.util.UUID;

/**
 * Checkpoint (scene version) endpoints. Every save, object mutation and
 * agent-run checkpoint writes a {@code scene_versions} row, so this list
 * is the scene's full append-only history, newest first.
 *
 * <ul>
 *   <li>{@code GET /api/v1/scenes/{sceneId}/versions} — metadata only
 *       (id, revision, object count, timestamp), never the full state.</li>
 *   <li>{@code POST /api/v1/scenes/{sceneId}/versions/{versionId}/restore}
 *       — restores that version's state as a NEW revision (history is
 *       never rewritten) and broadcasts {@code VERSION_RESTORED}. Body or
 *       query param must carry the current {@code expectedRevision}
 *       (stale → 409 STALE_REVISION); an active agent run → 409
 *       ACTIVE_AGENT_RUN. This is also the undo/redo primitive: restore
 *       the previous version to undo, restore the undone-from version to
 *       redo (see docs/api-contracts.md).</li>
 * </ul>
 *
 * <p>Both routes are owner-scoped through the scene's project exactly like
 * the scene APIs: a scene belonging to another user reads as 404.
 */
@RestController
@RequestMapping("/api/v1/scenes/{sceneId}/versions")
public class SceneVersionController {
  private final SceneDomainService domain;

  public SceneVersionController(SceneDomainService domain) {
    this.domain = domain;
  }

  @GetMapping
  public List<SceneDtos.VersionResponse> list(@RequestAttribute("userId") UUID userId,
                                              @PathVariable UUID sceneId) {
    return domain.listVersions(sceneId, userId).stream().map(this::toResponse).toList();
  }

  @PostMapping("/{versionId}/restore")
  @ResponseStatus(HttpStatus.OK)
  public SceneDtos.SceneResponse restore(@RequestAttribute("userId") UUID userId,
                                         @PathVariable UUID sceneId,
                                         @PathVariable UUID versionId,
                                         @RequestBody(required = false) JsonNode body,
                                         @RequestParam(required = false) Integer expectedRevisionParam) {
    Integer expectedRevision = expectedRevisionParam;
    if (body != null && body.has("expectedRevision")) expectedRevision = body.path("expectedRevision").asInt(-1);
    if (expectedRevision == null)
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
          "expectedRevision is required (body or ?expectedRevision=)");
    Scene restored = domain.restoreVersion(sceneId, versionId, userId, expectedRevision);
    return domain.toResponse(restored);
  }

  private SceneDtos.VersionResponse toResponse(SceneVersion v) {
    // Object count comes from the version's own stored state, not the live scene.
    int objectCount = 0;
    try {
      JsonNode state = new com.fasterxml.jackson.databind.ObjectMapper().readTree(v.getState());
      objectCount = state.path("objects").size();
    } catch (Exception e) {
      objectCount = 0; // a stored version row is always valid JSON by construction; never fail the list on it
    }
    return new SceneDtos.VersionResponse(v.getId(), v.getSceneId(), v.getRevision(), objectCount, v.getCreatedAt());
  }
}

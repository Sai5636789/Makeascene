package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;

/**
 * Thin facade over {@link SceneDomainService}: the Day 1 controller and
 * callers keep this API, while all state mutation and revision logic lives
 * in exactly one place — the domain service.
 */
@Service
public class SceneService {
  private final SceneDomainService domain;

  public SceneService(SceneDomainService domain) { this.domain = domain; }

  public List<Scene> list(UUID projectId, UUID ownerId) { return domain.list(projectId, ownerId); }

  @Transactional
  public Scene create(UUID projectId, UUID ownerId, String name) { return domain.create(projectId, ownerId, name); }

  public Scene get(UUID projectId, UUID sceneId, UUID ownerId) { return domain.get(projectId, sceneId, ownerId); }

  @Transactional
  public Scene save(UUID projectId, UUID sceneId, UUID ownerId, JsonNode doc) {
    return domain.saveFullDocument(projectId, sceneId, ownerId, doc);
  }

  @Transactional
  public void delete(UUID projectId, UUID sceneId, UUID ownerId) { domain.delete(projectId, sceneId, ownerId); }

  public SceneDtos.SceneResponse toResponse(Scene s) { return domain.toResponse(s); }
}

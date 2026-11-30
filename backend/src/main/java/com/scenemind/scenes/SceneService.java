package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.common.SceneValidator;
import com.scenemind.projects.ProjectService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

@Service
public class SceneService {
  private final SceneRepository scenes;
  private final SceneVersionRepository versions;
  private final ProjectService projects;
  private final SceneValidator validator;
  private final ObjectMapper mapper = new ObjectMapper();

  public SceneService(SceneRepository scenes, SceneVersionRepository versions, ProjectService projects, SceneValidator validator) {
    this.scenes = scenes; this.versions = versions; this.projects = projects; this.validator = validator;
  }

  public List<Scene> list(UUID projectId, UUID ownerId) {
    projects.getOwned(projectId, ownerId);
    return scenes.findByProjectIdOrderByCreatedAtDesc(projectId);
  }

  @Transactional
  public Scene create(UUID projectId, UUID ownerId, String name) {
    projects.getOwned(projectId, ownerId);
    Scene scene = new Scene();
    scene.setProjectId(projectId);
    scene.setName(name);
    ObjectNode doc = emptySceneDoc(scene.getId(), name);
    scene.setState(validator.write(doc));
    scene.setRevision(0);
    scenes.save(scene);
    saveVersion(scene);
    return scene;
  }

  public Scene get(UUID projectId, UUID sceneId, UUID ownerId) {
    projects.getOwned(projectId, ownerId);
    Scene s = scenes.findById(sceneId).orElseThrow(() -> new NoSuchElementException("Scene not found"));
    if (!s.getProjectId().equals(projectId)) throw new NoSuchElementException("Scene not found");
    return s;
  }

  /**
   * Save a full scene document. The body must carry revision == the stored revision;
   * a stale revision is rejected with 409. On success the revision increments by 1
   * server-side and a row is written to scene_versions.
   */
  @Transactional
  public Scene save(UUID projectId, UUID sceneId, UUID ownerId, JsonNode doc) {
    Scene scene = get(projectId, sceneId, ownerId);
    List<String> errors = validator.validate(doc);
    if (!errors.isEmpty()) throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "Scene validation failed: " + String.join("; ", errors));
    if (!doc.path("sceneId").asText("").equals(scene.getId().toString()))
      throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sceneId in document must match the scene id in the URL");
    int clientRevision = doc.path("revision").asInt(-1);
    if (clientRevision != scene.getRevision())
      throw new ResponseStatusException(HttpStatus.CONFLICT,
          "Stale revision: client sent " + clientRevision + " but current revision is " + scene.getRevision());
    int next = scene.getRevision() + 1;
    ObjectNode updated = doc.deepCopy();
    updated.put("revision", next);
    updated.put("name", scene.getName());
    scene.setState(validator.write(updated));
    scene.setRevision(next);
    scene.touch();
    scenes.save(scene);
    saveVersion(scene);
    return scene;
  }

  @Transactional
  public void delete(UUID projectId, UUID sceneId, UUID ownerId) { scenes.delete(get(projectId, sceneId, ownerId)); }

  private void saveVersion(Scene scene) {
    SceneVersion v = new SceneVersion();
    v.setSceneId(scene.getId()); v.setRevision(scene.getRevision()); v.setState(scene.getState());
    versions.save(v);
  }

  /** Builds the empty scene document from the shared contract (schemaVersion 1, revision 0, units meters). */
  public static ObjectNode emptySceneDoc(UUID sceneId, String name) {
    ObjectMapper m = new ObjectMapper();
    ObjectNode doc = m.createObjectNode();
    doc.put("sceneId", sceneId.toString());
    doc.put("schemaVersion", 1);
    doc.put("revision", 0);
    doc.put("name", name);
    doc.put("units", "meters");
    doc.set("objects", m.createArrayNode());
    ObjectNode lighting = m.createObjectNode();
    ObjectNode ambient = m.createObjectNode(); ambient.put("intensity", 0.6); ambient.put("color", "#ffffff");
    ObjectNode directional = m.createObjectNode(); directional.put("intensity", 1.2); directional.put("color", "#ffffff");
    directional.set("position", m.createArrayNode().add(5).add(8).add(5)); directional.put("castShadow", true);
    lighting.set("ambient", ambient); lighting.set("directional", directional);
    doc.set("lighting", lighting);
    ObjectNode env = m.createObjectNode(); env.put("backgroundColor", "#1a1d21"); env.put("gridVisible", true); env.put("gridSize", 20);
    doc.set("environment", env);
    return doc;
  }

  public SceneDtos.SceneResponse toResponse(Scene s) {
    JsonNode state = validator.parse(s.getState());
    return new SceneDtos.SceneResponse(s.getId(), s.getProjectId(), s.getName(), s.getRevision(), state, s.getCreatedAt(), s.getUpdatedAt());
  }
}

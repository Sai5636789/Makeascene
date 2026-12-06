package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.assets.CatalogAssetService;
import com.scenemind.common.ActiveAgentRunException;
import com.scenemind.common.AgentExecutionContext;
import com.scenemind.common.SceneValidator;
import com.scenemind.common.StaleRevisionException;
import com.scenemind.projects.ProjectService;
import com.scenemind.realtime.SceneEvent;
import com.scenemind.realtime.SceneEventPublisher;
import com.scenemind.realtime.SceneEventType;
import com.scenemind.spatial.SpatialValidationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import java.util.ArrayList;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;

/**
 * Authoritative scene domain service: the single place that mutates scene
 * state. Every mutation takes an {@code expectedRevision}, runs in one
 * transaction (apply to the JSONB state, bump the revision server-side,
 * write a {@code scene_versions} row), and rejects stale revisions with
 * {@link StaleRevisionException} (rendered as a structured 409).
 *
 * <p>Units are meters, rotations radians, pivots the geometric center of the
 * bounding box. Object ids are stable UUIDs. The MCP server worker builds on
 * this service; the REST controllers are thin wrappers over it.
 */
@Service
public class SceneDomainService {
  private static final Logger log = LoggerFactory.getLogger(SceneDomainService.class);

  private final SceneRepository scenes;
  private final SceneVersionRepository versions;
  private final ProjectService projects;
  private final SceneValidator validator;
  private final CatalogAssetService catalog;
  private final SpatialValidationService spatial;
  private final ActiveAgentRunChecker activeRuns;
  private final SceneEventPublisher events;
  private final ObjectMapper mapper = new ObjectMapper();

  public SceneDomainService(SceneRepository scenes, SceneVersionRepository versions,
                            ProjectService projects, SceneValidator validator,
                            CatalogAssetService catalog, SpatialValidationService spatial,
                            ActiveAgentRunChecker activeRuns,
                            SceneEventPublisher events) {
    this.scenes = scenes; this.versions = versions; this.projects = projects;
    this.validator = validator; this.catalog = catalog; this.spatial = spatial;
    this.activeRuns = activeRuns; this.events = events;
  }

  public record RoomCreation(Scene scene, List<UUID> objectIds, List<String> names) {}
  public record ObjectResult(Scene scene, JsonNode object) {}
  public record Checkpoint(Scene scene, SceneVersion version) {}

  /**
   * Writes a checkpoint of the current document: a new {@code scene_versions}
   * row and a server-side revision bump, exactly like a full-document save
   * with no content change. The client's {@code expectedRevision} must equal
   * the stored revision (stale → {@link StaleRevisionException}, 409).
   * The caller-supplied description is validated and returned to the caller
   * and logged; it is not persisted — {@code scene_versions} has no
   * description column and the schema contract is unchanged.
   */
  @Transactional
  public Checkpoint checkpoint(UUID sceneId, UUID ownerId, int expectedRevision, String description) {
    if (description != null && description.length() > 500)
      throw badRequest("description must be at most 500 characters");
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    Scene persisted = persist(scene, doc);
    SceneVersion version = versions.findTopBySceneIdOrderByRevisionDesc(scene.getId())
        .orElseThrow(() -> new IllegalStateException("No version row for checkpoint of scene " + sceneId));
    ObjectNode payload = SceneEvent.newPayload();
    payload.put("revision", persisted.getRevision());
    payload.put("checkpointId", version.getId().toString());
    if (description != null) payload.put("description", description);
    publish(SceneEventType.SCENE_SAVED, persisted, null, null, payload);
    return new Checkpoint(persisted, version);
  }

  /**
   * Active-run guard: while an agent run is QUEUED, RUNNING or VALIDATING
   * on this scene, human mutations are rejected with 409
   * {@code ACTIVE_AGENT_RUN}. Agent-initiated calls (MCP tools via
   * {@link AgentExecutionContext#runAsAgent} and the orchestrator's
   * pre/post-run checkpoints) bypass it — the distinction is the execution
   * context, not the caller identity, so a human can never smuggle a
   * mutation through by calling a domain method directly. Read-only loads
   * ({@link #get}) never check the guard.
   */
  public void checkHumanMutationAllowed(UUID sceneId) {
    if (AgentExecutionContext.isAgentCall()) return;
    activeRuns.activeRunIdForScene(sceneId).ifPresent(runId -> {
      throw new ActiveAgentRunException(sceneId, runId);
    });
  }

  /** Checkpoints (versions) for a scene, newest first. Owner-scoped; cross-owner reads as 404. */
  public List<SceneVersion> listVersions(UUID sceneId, UUID ownerId) {
    get(sceneId, ownerId);
    return versions.findBySceneIdOrderByRevisionDesc(sceneId);
  }

  /**
   * Restores a checkpoint as the current scene state — as a NEW revision,
   * never by rewriting history: the restored document is persisted with a
   * server-side revision bump and a fresh {@code scene_versions} row, so
   * every version that existed before the restore is still there
   * afterwards. This is also what editor Undo/Redo is built on (restore
   * the previous version to undo; restore the undone-from version to
   * redo). Owner-scoped (cross-owner → 404); a version from another scene
   * reads as 404; a stale {@code expectedRevision} → 409 STALE_REVISION;
   * an active agent run → 409 ACTIVE_AGENT_RUN. Broadcasts
   * {@code VERSION_RESTORED} on success (best-effort: a publish failure
   * never rolls the restore back).
   */
  @Transactional
  public Scene restoreVersion(UUID sceneId, UUID versionId, UUID ownerId, int expectedRevision) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    SceneVersion version = versions.findById(versionId)
        .filter(v -> v.getSceneId().equals(sceneId))
        .orElseThrow(() -> new NoSuchElementException("Scene version not found"));
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(version.getState());
    doc.put("name", scene.getName());
    Scene restored = persist(scene, doc);
    publishVersionRestored(scene, version, restored);
    return restored;
  }

  /**
   * Broadcasts VERSION_RESTORED via the realtime publisher. Exactly one
   * call site; a publish failure never rolls the restore back.
   */
  private void publishVersionRestored(Scene scene, SceneVersion restoredFrom, Scene restored) {
    ObjectNode payload = mapper.createObjectNode();
    payload.put("restoredFromVersionId", restoredFrom.getId().toString());
    payload.put("restoredFromRevision", restoredFrom.getRevision());
    payload.put("newRevision", restored.getRevision());
    try {
      publish(SceneEventType.VERSION_RESTORED, restored, null, null, payload);
    } catch (RuntimeException e) {
      // Broadcasting must never fail a restore that already persisted.
      log.warn("VERSION_RESTORED publish failed for scene={} (restore kept): {}", scene.getId(), e.getMessage());
    }
  }

  // ---- scene lifecycle (Day 1 semantics preserved) ----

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

  /** Owner-scoped load by scene id (used by the /api/v1/scenes/{id} routes). */
  public Scene get(UUID sceneId, UUID ownerId) {
    Scene scene = scenes.findById(sceneId)
        .orElseThrow(() -> new NoSuchElementException("Scene not found"));
    projects.getOwned(scene.getProjectId(), ownerId);
    return scene;
  }

  public Scene get(UUID projectId, UUID sceneId, UUID ownerId) {
    Scene scene = get(sceneId, ownerId);
    if (!scene.getProjectId().equals(projectId)) throw new NoSuchElementException("Scene not found");
    return scene;
  }

  /**
   * Deletes a scene (owner-scoped). A scene with an active agent run
   * (QUEUED/RUNNING/VALIDATING) cannot be deleted: the run's next
   * tool-call insert would fail on the cascade-deleted run row, so the
   * delete is rejected with 409 {@code ACTIVE_AGENT_RUN} instead — cancel
   * the run first, then delete. This is the same guard human mutations
   * already go through ({@link #checkHumanMutationAllowed}).
   */
  @Transactional
  public void delete(UUID projectId, UUID sceneId, UUID ownerId) {
    Scene scene = get(projectId, sceneId, ownerId);
    checkHumanMutationAllowed(scene.getId());
    scenes.delete(scene);
  }

  /**
   * Save a full scene document (Day 1 PUT semantics). The body's revision
   * must equal the stored revision; stale → structured 409. On success the
   * revision increments server-side and a scene_versions row is written.
   */
  @Transactional
  public Scene saveFullDocument(UUID projectId, UUID sceneId, UUID ownerId, JsonNode doc) {
    Scene scene = get(projectId, sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    List<String> errors = validator.validate(doc);
    if (!errors.isEmpty()) throw badRequest("Scene validation failed: " + String.join("; ", errors));
    if (!doc.path("sceneId").asText("").equals(scene.getId().toString()))
      throw badRequest("sceneId in document must match the scene id in the URL");
    int clientRevision = doc.path("revision").asInt(-1);
    checkRevision(scene, clientRevision);
    ObjectNode updated = doc.deepCopy();
    updated.put("name", scene.getName());
    Scene persisted = persist(scene, updated);
    ObjectNode updatedPayload = SceneEvent.newPayload();
    updatedPayload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_UPDATED, persisted, null, null, updatedPayload);
    ObjectNode savedPayload = SceneEvent.newPayload();
    savedPayload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_SAVED, persisted, null, null, savedPayload);
    return persisted;
  }

  /**
   * Validated scene import (POST .../scenes/{id}/import). The request body
   * is a complete scene document in the same schema as an export. It is
   * validated twice before anything is written: first against the JSON
   * Schema (via {@link SceneValidator}), then against the spatial
   * validator — either failure rejects the import with 400 and a message
   * naming the check that failed and why. A spatially WARNING document
   * (only partial-support warnings, no errors) is accepted; only INVALID
   * is rejected.
   *
   * <p>On success the document replaces the scene's content as a normal
   * revision: revision bumps server-side, a {@code scene_versions} row is
   * written, and SCENE_UPDATED + SCENE_SAVED are broadcast — exactly like
   * a full-document save. The document's own {@code sceneId},
   * {@code name} and {@code revision} are ignored and forced to the
   * target scene (so an export of scene A imports cleanly into scene B);
   * the document must still carry them, because the schema requires them.
   * {@code expectedRevision} must equal the stored revision (stale → 409
   * STALE_REVISION); an active agent run → 409 ACTIVE_AGENT_RUN;
   * cross-owner → 404.
   */
  @Transactional
  public Scene importDocument(UUID sceneId, UUID ownerId, int expectedRevision, JsonNode doc) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    if (doc == null || !doc.isObject()) throw badRequest("import body must be a scene document (JSON object)");
    List<String> errors = validator.validate(doc);
    if (!errors.isEmpty())
      throw badRequest("Scene import failed schema validation: " + String.join("; ", errors));
    var spatialResult = spatial.validate(doc);
    if ("INVALID".equals(spatialResult.status())) {
      String detail = spatialResult.issues().stream()
          .map(i -> i.type() + ": " + i.message())
          .collect(java.util.stream.Collectors.joining("; "));
      throw badRequest("Scene import failed spatial validation: " + detail);
    }
    checkRevision(scene, expectedRevision);
    ObjectNode updated = doc.deepCopy();
    updated.put("sceneId", scene.getId().toString());
    updated.put("name", scene.getName());
    Scene persisted = persist(scene, updated);
    ObjectNode updatedPayload = SceneEvent.newPayload();
    updatedPayload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_UPDATED, persisted, null, null, updatedPayload);
    ObjectNode savedPayload = SceneEvent.newPayload();
    savedPayload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_SAVED, persisted, null, null, savedPayload);
    return persisted;
  }

  // ---- object mutations ----

  /** Adds one object; generates a UUID id when the body omits it. */
  @Transactional
  public ObjectResult addObject(UUID sceneId, UUID ownerId, int expectedRevision, JsonNode object) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    if (object == null || !object.isObject()) throw badRequest("object must be a JSON object");
    ObjectNode obj = object.deepCopy();
    String idText = obj.path("id").asText("");
    UUID id;
    if (idText.isBlank()) {
      id = UUID.randomUUID();
      obj.put("id", id.toString());
    } else {
      try { id = UUID.fromString(idText); }
      catch (IllegalArgumentException e) { throw badRequest("object id must be a UUID: " + idText); }
      if (findObject(doc, id) != null) throw badRequest("an object with id " + id + " already exists");
    }
    applyObjectDefaults(obj);
    validateObject(obj);
    ((ArrayNode) doc.path("objects")).add(obj);
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    publish(SceneEventType.OBJECT_ADDED, persisted, null, id, obj.deepCopy());
    return new ObjectResult(persisted, obj);
  }

  /** Patches one object; unspecified properties are preserved. Returns the persisted scene. */
  @Transactional
  public Scene updateObject(UUID sceneId, UUID ownerId, int expectedRevision, UUID objectId, JsonNode patch) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    ObjectNode obj = findObject(doc, objectId);
    if (obj == null) throw new NoSuchElementException("Object not found: " + objectId);
    if (patch == null || !patch.isObject()) throw badRequest("patch must be a JSON object");
    patch.fields().forEachRemaining(e -> {
      if (e.getKey().equals("id")) return; // ids are stable; never patched
      JsonNode value = e.getValue();
      if ((e.getKey().equals("material") || e.getKey().equals("dimensions")) && value.isObject() && obj.path(e.getKey()).isObject()) {
        ObjectNode merged = ((ObjectNode) obj.path(e.getKey())).deepCopy();
        value.fields().forEachRemaining(f -> merged.set(f.getKey(), f.getValue()));
        obj.set(e.getKey(), merged);
      } else {
        obj.set(e.getKey(), value);
      }
    });
    validateObject(obj);
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    JsonNode updatedObject = persistedObject(persisted, objectId);
    publish(SceneEventType.OBJECT_UPDATED, persisted, null, objectId,
        updatedObject == null ? patch.deepCopy() : updatedObject.deepCopy());
    return persisted;
  }

  /** Removes one object. Returns the persisted scene. */
  @Transactional
  public Scene removeObject(UUID sceneId, UUID ownerId, int expectedRevision, UUID objectId) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    JsonNode removedObject = findObject(doc, objectId);
    ArrayNode objects = (ArrayNode) doc.path("objects");
    boolean removed = false;
    for (int i = 0; i < objects.size(); i++) {
      if (objects.get(i).path("id").asText("").equals(objectId.toString())) {
        objects.remove(i);
        removed = true;
        break;
      }
    }
    if (!removed) throw new NoSuchElementException("Object not found: " + objectId);
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    ObjectNode payload = SceneEvent.newPayload();
    payload.put("objectId", objectId.toString());
    if (removedObject != null) payload.put("name", removedObject.path("name").asText(""));
    publish(SceneEventType.OBJECT_REMOVED, persisted, null, objectId, payload);
    return persisted;
  }

  /** Replaces an object's material (merged over the existing one). Returns the persisted scene. */
  @Transactional
  public Scene updateMaterial(UUID sceneId, UUID ownerId, int expectedRevision, UUID objectId, JsonNode material) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    ObjectNode obj = findObject(doc, objectId);
    if (obj == null) throw new NoSuchElementException("Object not found: " + objectId);
    if (material == null || !material.isObject()) throw badRequest("material must be a JSON object");
    ObjectNode merged = obj.path("material").isObject() ? ((ObjectNode) obj.path("material")).deepCopy() : mapper.createObjectNode();
    material.fields().forEachRemaining(e -> merged.set(e.getKey(), e.getValue()));
    obj.set("material", merged);
    validateObject(obj);
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    JsonNode updatedObject = persistedObject(persisted, objectId);
    publish(SceneEventType.OBJECT_UPDATED, persisted, null, objectId,
        updatedObject == null ? obj.deepCopy() : updatedObject.deepCopy());
    return persisted;
  }

  /** Replaces/merges the scene lighting block. Returns the persisted scene. */
  @Transactional
  public Scene updateLighting(UUID sceneId, UUID ownerId, int expectedRevision, JsonNode lighting) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    ObjectNode doc = parseState(scene);
    if (lighting == null || !lighting.isObject()) throw badRequest("lighting must be a JSON object");
    ObjectNode merged = doc.path("lighting").isObject() ? ((ObjectNode) doc.path("lighting")).deepCopy() : mapper.createObjectNode();
    lighting.fields().forEachRemaining(e -> {
      JsonNode value = e.getValue();
      if (value.isObject() && merged.path(e.getKey()).isObject()) {
        ObjectNode sub = ((ObjectNode) merged.path(e.getKey())).deepCopy();
        value.fields().forEachRemaining(f -> sub.set(f.getKey(), f.getValue()));
        merged.set(e.getKey(), sub);
      } else {
        merged.set(e.getKey(), value);
      }
    });
    doc.set("lighting", merged);
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    ObjectNode payload = SceneEvent.newPayload();
    payload.set("lighting", merged.deepCopy());
    payload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_UPDATED, persisted, null, null, payload);
    return persisted;
  }

  // ---- room construction (see docs/scene-schema.md for the convention) ----

  /**
   * Builds a room as plain scene objects (no schema change): a Floor plane
   * at y=0 plus Wall North/South/East/West boxes standing on the floor
   * edges, and an optional Ceiling plane. Any previous room objects (Floor,
   * Wall *, Ceiling) are replaced in the same revision bump.
   */
  @Transactional
  public RoomCreation createRoom(UUID sceneId, UUID ownerId, int expectedRevision,
                                double width, double depth, double height, double wallThickness,
                                JsonNode floorMaterial, JsonNode wallMaterial, boolean ceiling) {
    Scene scene = get(sceneId, ownerId);
    checkHumanMutationAllowed(sceneId);
    checkRevision(scene, expectedRevision);
    if (!Double.isFinite(width) || !Double.isFinite(depth) || !Double.isFinite(height) || !Double.isFinite(wallThickness))
      throw badRequest("room width, depth, height and wallThickness must be finite numbers");
    if (width <= 0 || depth <= 0 || height <= 0 || wallThickness <= 0)
      throw badRequest("room width, depth, height and wallThickness must be > 0");
    if (wallThickness >= Math.min(width, depth) / 2)
      throw badRequest("wallThickness must be less than half the smaller floor side");
    ObjectNode floorMat = materialFrom(floorMaterial, "#9c8a70");
    ObjectNode wallMat = materialFrom(wallMaterial, "#e8e4dc");

    ObjectNode doc = parseState(scene);
    ArrayNode objects = (ArrayNode) doc.path("objects");
    List<String> roomNames = List.of("Floor", "Wall North", "Wall South", "Wall East", "Wall West", "Ceiling");
    for (int i = objects.size() - 1; i >= 0; i--) {
      if (roomNames.contains(objects.get(i).path("name").asText(""))) objects.remove(i);
    }

    List<UUID> ids = new ArrayList<>();
    List<String> names = new ArrayList<>();
    ids.add(addRoomObject(objects, names, "Floor", "plane", 0, 0, 0,
        new double[]{-Math.PI / 2, 0, 0}, dims(mapper.createObjectNode().put("width", width).put("height", depth)), floorMat));
    double halfH = height / 2.0;
    ObjectNode nsDims = dims(mapper.createObjectNode()
        .put("width", width + 2 * wallThickness).put("height", height).put("depth", wallThickness));
    ObjectNode ewDims = dims(mapper.createObjectNode()
        .put("width", wallThickness).put("height", height).put("depth", depth));
    ids.add(addRoomObject(objects, names, "Wall North", "box", 0, halfH, -depth / 2, new double[]{0, 0, 0}, nsDims, wallMat));
    ids.add(addRoomObject(objects, names, "Wall South", "box", 0, halfH, depth / 2, new double[]{0, 0, 0}, nsDims, wallMat));
    ids.add(addRoomObject(objects, names, "Wall East", "box", width / 2, halfH, 0, new double[]{0, 0, 0}, ewDims, wallMat));
    ids.add(addRoomObject(objects, names, "Wall West", "box", -width / 2, halfH, 0, new double[]{0, 0, 0}, ewDims, wallMat));
    if (ceiling) {
      ids.add(addRoomObject(objects, names, "Ceiling", "plane", 0, height, 0,
          new double[]{Math.PI / 2, 0, 0}, dims(mapper.createObjectNode().put("width", width).put("height", depth)), wallMat));
    }
    validateDocument(doc);
    Scene persisted = persist(scene, doc);
    ObjectNode payload = SceneEvent.newPayload();
    ArrayNode idsNode = payload.putArray("objectIds");
    ids.forEach(id -> idsNode.add(id.toString()));
    ArrayNode namesNode = payload.putArray("names");
    names.forEach(namesNode::add);
    payload.put("revision", persisted.getRevision());
    publish(SceneEventType.SCENE_UPDATED, persisted, null, null, payload);
    return new RoomCreation(persisted, ids, names);
  }

  private UUID addRoomObject(ArrayNode objects, List<String> names, String name, String type,
                             double x, double y, double z, double[] rotation,
                             ObjectNode dimensions, ObjectNode material) {
    UUID id = UUID.randomUUID();
    ObjectNode obj = mapper.createObjectNode();
    obj.put("id", id.toString());
    obj.put("name", name);
    obj.put("type", type);
    obj.set("position", vec(x, y, z));
    obj.set("rotation", vec(rotation[0], rotation[1], rotation[2]));
    obj.set("scale", vec(1, 1, 1));
    obj.set("dimensions", dimensions);
    obj.set("material", material);
    obj.put("visible", true);
    objects.add(obj);
    names.add(name);
    return id;
  }

  private ObjectNode dims(ObjectNode dims) { return dims; }

  private ArrayNode vec(double x, double y, double z) {
    ArrayNode a = mapper.createArrayNode();
    a.add(x); a.add(y); a.add(z);
    return a;
  }

  /** Accepts a hex color string, a material object, or null (→ default color). */
  private ObjectNode materialFrom(JsonNode input, String defaultColor) {
    ObjectNode mat = mapper.createObjectNode();
    mat.put("color", defaultColor);
    mat.put("metalness", 0);
    mat.put("roughness", 0.8);
    mat.put("opacity", 1);
    if (input == null || input.isNull()) return mat;
    if (input.isTextual()) {
      String color = input.asText();
      if (!color.matches("^#[0-9a-fA-F]{6}$")) throw badRequest("material color must be a #rrggbb hex string: " + color);
      mat.put("color", color);
      return mat;
    }
    if (input.isObject()) {
      input.fields().forEachRemaining(e -> mat.set(e.getKey(), e.getValue()));
      return mat;
    }
    throw badRequest("material must be a #rrggbb color string or a material object");
  }

  // ---- shared helpers ----

  // ---- realtime events ----

  /**
   * Publishes one event for the persisted scene. Called only after
   * {@link #persist} succeeds, still inside the transaction — the
   * publisher defers delivery until after commit, so a later rollback in
   * the same transaction emits nothing.
   */
  private void publish(SceneEventType type, Scene scene, UUID runId, UUID objectId, JsonNode payload) {
    events.publish(SceneEvent.create(type, scene.getProjectId(), scene.getId(),
        runId, objectId, scene.getRevision(), payload));
  }

  /** Reads one object back out of a persisted scene's stored document. */
  private JsonNode persistedObject(Scene scene, UUID objectId) {
    return findObject(parseState(scene), objectId);
  }

  /** The one persistence path: bump revision server-side, store state, write a version row. */
  private Scene persist(Scene scene, ObjectNode doc) {
    int next = scene.getRevision() + 1;
    doc.put("revision", next);
    scene.setState(validator.write(doc));
    scene.setRevision(next);
    scene.touch();
    try {
      scenes.save(scene);
      saveVersion(scene);
      // Force the inserts now: two transactions that both passed
      // checkRevision with the same expected revision would otherwise
      // collide only at commit, surfacing as a 500 duplicate-key error
      // on scene_versions(scene_id, revision). The loser gets a clean
      // 409 instead — the winning transaction already holds revision
      // {@code next}, so that is the current revision.
      versions.flush();
    } catch (DataIntegrityViolationException e) {
      throw new StaleRevisionException(next - 1, next);
    }
    return scene;
  }

  private void saveVersion(Scene scene) {
    SceneVersion v = new SceneVersion();
    v.setSceneId(scene.getId()); v.setRevision(scene.getRevision()); v.setState(scene.getState());
    versions.save(v);
  }

  public void checkRevision(Scene scene, int expectedRevision) {
    if (expectedRevision != scene.getRevision())
      throw new StaleRevisionException(expectedRevision, scene.getRevision());
  }

  private ObjectNode parseState(Scene scene) {
    return parseState(scene.getState());
  }

  private ObjectNode parseState(String state) {
    JsonNode node = validator.parse(state);
    if (!node.isObject()) throw new IllegalStateException("Stored scene state is not an object");
    return (ObjectNode) node;
  }

  private ObjectNode findObject(ObjectNode doc, UUID objectId) {
    for (JsonNode o : doc.path("objects")) {
      if (o.path("id").asText("").equals(objectId.toString()) && o.isObject()) return (ObjectNode) o;
    }
    return null;
  }

  /** Fills the defaults a new object may omit: rotation, scale, visible, material, asset dimensions. */
  private void applyObjectDefaults(ObjectNode obj) {
    if (!obj.has("rotation")) obj.set("rotation", vec(0, 0, 0));
    if (!obj.has("scale")) obj.set("scale", vec(1, 1, 1));
    if (!obj.has("visible")) obj.put("visible", true);
    if (!obj.has("material")) {
      ObjectNode mat = mapper.createObjectNode();
      mat.put("color", "#cccccc"); mat.put("metalness", 0); mat.put("roughness", 0.8); mat.put("opacity", 1);
      obj.set("material", mat);
    }
    if ("asset".equals(obj.path("type").asText()) && !obj.has("dimensions")) {
      String assetId = obj.path("assetId").asText(null);
      if (assetId != null && catalog.exists(assetId)) {
        double[] d = catalog.dimensions(assetId);
        ObjectNode dims = mapper.createObjectNode();
        dims.put("width", d[0]); dims.put("height", d[1]); dims.put("depth", d[2]);
        obj.set("dimensions", dims);
      }
    }
  }

  /** Field-level input validation for a single object (before whole-document schema validation). */
  private void validateObject(JsonNode obj) {
    String name = obj.path("name").asText("");
    if (name.isBlank() || name.length() > 200)
      throw badRequest("object name must be 1..200 characters");
    String type = obj.path("type").asText("");
    if (!List.of("box", "sphere", "cylinder", "plane", "cone", "asset").contains(type))
      throw badRequest("object type must be one of box, sphere, cylinder, plane, cone, asset");
    requireFiniteNumbers(obj, "object '" + name + "'");
    requireVec3(obj.path("position"), "position");
    requireVec3(obj.path("rotation"), "rotation");
    JsonNode scale = obj.path("scale");
    requireVec3(scale, "scale");
    for (JsonNode s : scale) {
      if (s.asDouble() <= 0) throw badRequest("object '" + name + "': scale components must be > 0");
    }
    JsonNode dims = obj.path("dimensions");
    if (!dims.isObject()) throw badRequest("object '" + name + "': dimensions are required");
    dims.fields().forEachRemaining(e -> {
      if (!e.getValue().isNumber() || !Double.isFinite(e.getValue().asDouble()) || e.getValue().asDouble() <= 0)
        throw badRequest("object '" + name + "': dimension '" + e.getKey() + "' must be a finite number > 0");
    });
    if ("asset".equals(type)) {
      String assetId = obj.path("assetId").asText("");
      if (assetId.isBlank()) throw badRequest("object '" + name + "': assetId is required when type is 'asset'");
      if (!catalog.exists(assetId)) throw badRequest("object '" + name + "': unknown assetId '" + assetId + "'");
    }
    JsonNode material = obj.path("material");
    if (!material.isObject() || !material.path("color").asText("").matches("^#[0-9a-fA-F]{6}$"))
      throw badRequest("object '" + name + "': material.color must be a #rrggbb hex string");
    for (String factor : List.of("metalness", "roughness", "opacity")) {
      JsonNode f = material.path(factor);
      if (f.isNumber() && (f.asDouble() < 0 || f.asDouble() > 1))
        throw badRequest("object '" + name + "': material." + factor + " must be 0..1");
    }
  }

  private void requireVec3(JsonNode node, String field) {
    if (!node.isArray() || node.size() != 3)
      throw badRequest(field + " must be an array of 3 numbers");
    for (JsonNode n : node) {
      if (!n.isNumber() || !Double.isFinite(n.asDouble()))
        throw badRequest(field + " must contain only finite numbers");
    }
  }

  /** Rejects non-finite numbers anywhere in a node (JSON cannot spell NaN/Infinity, but 1e999 parses to Infinity). */
  private void requireFiniteNumbers(JsonNode node, String what) {
    if (node.isFloatingPointNumber() && !Double.isFinite(node.asDouble()))
      throw badRequest(what + " contains a non-finite number");
    if (node.isArray() || node.isObject()) node.forEach(child -> requireFiniteNumbers(child, what));
  }

  private void validateDocument(ObjectNode doc) {
    List<String> errors = validator.validate(doc);
    if (!errors.isEmpty()) throw badRequest("Scene validation failed: " + String.join("; ", errors));
  }

  private ResponseStatusException badRequest(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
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

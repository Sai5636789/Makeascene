package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.realtime.SceneEvent;
import com.scenemind.realtime.SceneEventPublisher;
import com.scenemind.realtime.SceneEventType;
import com.scenemind.spatial.SpatialValidationDtos.ValidationResult;
import com.scenemind.spatial.SpatialValidationService;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import org.springframework.web.server.ResponseStatusException;
import java.util.UUID;

/**
 * Object-level scene endpoints. Every route exists in two forms: the
 * top-level form the task specifies ({@code /api/v1/scenes/{id}/...}) and
 * the project-scoped mirror consistent with the Day 1 scene routes
 * ({@code /api/v1/projects/{projectId}/scenes/{sceneId}/...}). Both are
 * owner-scoped and delegate to the same {@link SceneDomainService}.
 *
 * <p>Every mutation takes {@code expectedRevision} and returns the new
 * revision; a stale revision gets a structured 409 with
 * {@code code: "STALE_REVISION"} and {@code currentRevision}.
 */
@RestController
public class SceneObjectController {
  private final SceneDomainService domain;
  private final SpatialValidationService validation;
  private final SceneEventPublisher events;
  private final ObjectMapper mapper;

  public SceneObjectController(SceneDomainService domain, SpatialValidationService validation,
                               SceneEventPublisher events, ObjectMapper mapper) {
    this.domain = domain; this.validation = validation; this.events = events; this.mapper = mapper;
  }

  @GetMapping("/api/v1/scenes/{sceneId}")
  public SceneDtos.SceneResponse get(@RequestAttribute("userId") UUID userId,
                                     @PathVariable UUID sceneId) {
    return domain.toResponse(domain.get(sceneId, userId));
  }

  @PostMapping({"/api/v1/scenes/{sceneId}/objects",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/objects"})
  @ResponseStatus(HttpStatus.CREATED)
  public SceneDtos.ObjectMutationResponse addObject(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable(required = false) UUID projectId,
      @RequestBody JsonNode body) {
    resolve(projectId, sceneId, userId);
    int expectedRevision = expectedRevision(body);
    JsonNode object = body.path("object");
    if (object.isMissingNode()) throw badRequest("body must contain 'object'");
    SceneDomainService.ObjectResult result = domain.addObject(sceneId, userId, expectedRevision, object);
    return new SceneDtos.ObjectMutationResponse(result.object(), result.scene().getId(), result.scene().getRevision());
  }

  @PatchMapping({"/api/v1/scenes/{sceneId}/objects/{objectId}",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/objects/{objectId}"})
  public SceneDtos.ObjectMutationResponse updateObject(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable UUID objectId,
      @PathVariable(required = false) UUID projectId,
      @RequestBody JsonNode body) {
    resolve(projectId, sceneId, userId);
    int expectedRevision = expectedRevision(body);
    ObjectNode patch = body.deepCopy();
    patch.remove("expectedRevision");
    Scene scene = domain.updateObject(sceneId, userId, expectedRevision, objectId, patch);
    return new SceneDtos.ObjectMutationResponse(findObject(scene, objectId.toString()), scene.getId(), scene.getRevision());
  }

  @DeleteMapping({"/api/v1/scenes/{sceneId}/objects/{objectId}",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/objects/{objectId}"})
  public SceneDtos.RemoveObjectResponse removeObject(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable UUID objectId,
      @PathVariable(required = false) UUID projectId,
      @RequestBody(required = false) JsonNode body,
      @RequestParam(required = false) Integer expectedRevisionParam) {
    resolve(projectId, sceneId, userId);
    Integer expectedRevision = expectedRevisionParam;
    if (body != null && body.has("expectedRevision")) expectedRevision = body.path("expectedRevision").asInt(-1);
    if (expectedRevision == null) throw badRequest("expectedRevision is required (body or ?expectedRevision=)");
    Scene scene = domain.removeObject(sceneId, userId, expectedRevision, objectId);
    return new SceneDtos.RemoveObjectResponse(objectId, scene.getId(), scene.getRevision());
  }

  @PostMapping({"/api/v1/scenes/{sceneId}/validate",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/validate"})
  public ValidationResult validate(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable(required = false) UUID projectId) {
    Scene scene = resolve(projectId, sceneId, userId);
    JsonNode doc = domain.toResponse(scene).state();
    ValidationResult result = validation.validate(doc);
    events.publish(SceneEvent.create(SceneEventType.VALIDATION_COMPLETED,
        scene.getProjectId(), scene.getId(), null, null, scene.getRevision(),
        mapper.valueToTree(result)));
    return result;
  }

  /**
   * Room construction (addition beyond the Day 2 task list, needed by the
   * frontend room UI): builds Floor + four walls (+ optional ceiling) as
   * plain objects via the domain service. Body:
   * {@code {expectedRevision, width, depth, height, wallThickness,
   * floorMaterial, wallMaterial, ceiling}} — materials are #rrggbb strings
   * or material objects; {@code ceiling} defaults to false.
   */
  @PostMapping({"/api/v1/scenes/{sceneId}/room",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/room"})
  @ResponseStatus(HttpStatus.CREATED)
  public SceneDtos.RoomResponse createRoom(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable(required = false) UUID projectId,
      @RequestBody JsonNode body) {
    resolve(projectId, sceneId, userId);
    int expectedRevision = expectedRevision(body);
    double width = body.path("width").asDouble(0);
    double depth = body.path("depth").asDouble(0);
    double height = body.path("height").asDouble(0);
    double wallThickness = body.path("wallThickness").asDouble(0);
    boolean ceiling = body.path("ceiling").asBoolean(false);
    JsonNode floorMaterial = body.has("floorMaterial") ? body.get("floorMaterial") : null;
    JsonNode wallMaterial = body.has("wallMaterial") ? body.get("wallMaterial") : null;
    SceneDomainService.RoomCreation room = domain.createRoom(sceneId, userId, expectedRevision,
        width, depth, height, wallThickness, floorMaterial, wallMaterial, ceiling);
    return new SceneDtos.RoomResponse(room.objectIds(), room.names(),
        new SceneDtos.RoomDims(width, depth, height, wallThickness, ceiling),
        room.scene().getId(), room.scene().getRevision());
  }

  /**
   * Validated scene import: the request body is a complete scene document
   * (same schema as an export — see docs/api-contracts.md). The body's
   * own {@code revision} is ignored; the current revision must be passed
   * as {@code ?expectedRevision=} instead, because the body IS the
   * document and the schema forbids extra fields. Missing
   * {@code expectedRevision} → 400, stale → 409 STALE_REVISION, invalid
   * document → 400 naming the failed check (schema or spatial), an active
   * agent run → 409 ACTIVE_AGENT_RUN, cross-owner → 404. On success the
   * document replaces the scene as a normal revision bump and returns the
   * updated scene (same shape as GET /api/v1/scenes/{id}).
   */
  @PostMapping({"/api/v1/scenes/{sceneId}/import",
      "/api/v1/projects/{projectId}/scenes/{sceneId}/import"})
  public SceneDtos.SceneResponse importScene(
      @RequestAttribute("userId") UUID userId,
      @PathVariable UUID sceneId,
      @PathVariable(required = false) UUID projectId,
      @RequestBody JsonNode body,
      @RequestParam(required = false) Integer expectedRevision) {
    resolve(projectId, sceneId, userId);
    if (expectedRevision == null)
      throw badRequest("expectedRevision is required (?expectedRevision=)");
    Scene scene = domain.importDocument(sceneId, userId, expectedRevision, body);
    return domain.toResponse(scene);
  }

  /** Enforces the project binding on the project-scoped routes; a no-op for the top-level routes. */
  private Scene resolve(UUID projectId, UUID sceneId, UUID ownerId) {
    return projectId == null ? domain.get(sceneId, ownerId) : domain.get(projectId, sceneId, ownerId);
  }

  private int expectedRevision(JsonNode body) {
    if (body == null || !body.has("expectedRevision") || !body.path("expectedRevision").isIntegralNumber())
      throw badRequest("expectedRevision is required and must be an integer");
    return body.path("expectedRevision").asInt();
  }

  private JsonNode findObject(Scene scene, String objectId) {
    if (objectId == null) return null;
    for (JsonNode o : domain.toResponse(scene).state().path("objects")) {
      if (objectId.equals(o.path("id").asText())) return o;
    }
    return null;
  }

  private ResponseStatusException badRequest(String message) {
    return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
  }
}

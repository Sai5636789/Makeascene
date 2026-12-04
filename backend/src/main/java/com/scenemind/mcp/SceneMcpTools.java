package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.assets.CatalogAsset;
import com.scenemind.assets.CatalogAssetService;
import com.scenemind.common.ActiveAgentRunException;
import com.scenemind.common.AgentExecutionContext;
import com.scenemind.common.SceneValidator;
import com.scenemind.common.StaleRevisionException;
import com.scenemind.scenes.Scene;
import com.scenemind.scenes.SceneDomainService;
import com.scenemind.spatial.SpatialValidationDtos.ValidationResult;
import com.scenemind.spatial.SpatialValidationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The nine SceneMind MCP tools, served by the integrated MCP server
 * (Streamable HTTP, {@code POST /mcp}). Every tool delegates to the same
 * {@link SceneDomainService} the REST controllers use — there is no
 * duplicated business logic here, only argument shaping and result shaping.
 *
 * <p>Authorization: tools take no {@code userId} parameter and never trust
 * anything the model claims about identity. The owner is the authenticated
 * user of the HTTP request that carried the MCP session, captured into the
 * MCP transport context by {@link McpServerConfig} (and, when the tool
 * happens to run on the request thread, readable from the Spring Security
 * context as a fallback). A tool call with no authenticated execution
 * context fails.
 *
 * <p>Results are JSON strings (one JSON object per call). Errors are thrown
 * as {@link McpToolException} whose message is a JSON error object
 * ({@code {error: {code, message, status, ...}}}); Spring AI turns a thrown
 * exception into a {@code CallToolResult} with {@code isError=true}, so the
 * client sees a structured MCP error result. A stale
 * {@code expectedRevision} mirrors the REST 409: code
 * {@code STALE_REVISION} with the {@code currentRevision}.
 */
@Component
public class SceneMcpTools {
  private static final Logger log = LoggerFactory.getLogger(SceneMcpTools.class);
  private static final List<String> GEOMETRY_TYPES = List.of("box", "sphere", "cylinder", "plane", "cone");

  private final SceneDomainService domain;
  private final SpatialValidationService validation;
  private final CatalogAssetService catalog;
  private final SceneValidator sceneValidator;
  private final ObjectMapper mapper;

  public SceneMcpTools(SceneDomainService domain, SpatialValidationService validation,
                       CatalogAssetService catalog, SceneValidator sceneValidator,
                       ObjectMapper mapper) {
    this.domain = domain;
    this.validation = validation;
    this.catalog = catalog;
    this.sceneValidator = sceneValidator;
    this.mapper = mapper;
  }

  // ---- 1. get_scene_context ----

  @Tool(name = "get_scene_context",
      description = "Read the current context of a scene: revision, room dimensions, all existing objects with their ids and transformations, lighting and scene constraints. Use before planning any edit.")
  public String getSceneContext(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId) {
    return guard("get_scene_context", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      Scene scene = domain.get(id, owner);
      JsonNode doc = domain.toResponse(scene).state();
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("name", scene.getName());
      out.put("revision", scene.getRevision());
      out.put("schemaVersion", doc.path("schemaVersion").asInt());
      out.put("units", doc.path("units").asText("meters"));

      ObjectNode room = mapper.createObjectNode();
      JsonNode floor = findByName(doc, "Floor");
      JsonNode wallNorth = findByName(doc, "Wall North");
      if (floor != null) {
        room.put("width", floor.path("dimensions").path("width").asDouble());
        room.put("depth", floor.path("dimensions").path("height").asDouble());
      } else {
        room.putNull("width");
        room.putNull("depth");
      }
      if (wallNorth != null) {
        room.put("height", wallNorth.path("dimensions").path("height").asDouble());
        room.put("wallThickness", wallNorth.path("dimensions").path("depth").asDouble());
      } else {
        room.putNull("height");
        room.putNull("wallThickness");
      }
      out.set("room", room);

      ArrayNode objects = mapper.createArrayNode();
      for (JsonNode o : doc.path("objects")) {
        ObjectNode copy = mapper.createObjectNode();
        copy.put("id", o.path("id").asText());
        copy.put("name", o.path("name").asText());
        copy.put("type", o.path("type").asText());
        if (o.has("assetId")) copy.put("assetId", o.path("assetId").asText());
        copy.set("position", o.path("position"));
        copy.set("rotation", o.path("rotation"));
        copy.set("scale", o.path("scale"));
        copy.set("dimensions", o.path("dimensions"));
        copy.set("material", o.path("material"));
        copy.put("visible", o.path("visible").asBoolean(true));
        objects.add(copy);
      }
      out.set("objects", objects);
      out.put("objectCount", objects.size());
      out.set("lighting", doc.path("lighting"));
      out.set("environment", doc.path("environment"));
      out.put("constraints", "Units are meters; rotations are radians; object pivots are the geometric center of the bounding box; every mutation needs the current revision as expectedRevision.");
      return out.toString();
    });
  }

  // ---- 2. search_assets ----

  @Tool(name = "search_assets",
      description = "Search the real procedural asset catalog by free text and/or category. Returns matching asset ids, names, dimensions, categories and descriptions. Use the returned asset id with add_object.")
  public String searchAssets(ToolContext toolContext,
      @ToolParam(description = "Free-text query matched against asset name, description and tags; omit for all assets", required = false) String query,
      @ToolParam(description = "Category filter, e.g. Living, Bedroom, Architecture; omit for all categories", required = false) String category,
      @ToolParam(description = "Maximum results, 1..50; default 10", required = false) Integer maximumResults) {
    return guard("search_assets", null, () -> {
      int max = maximumResults == null ? 10 : maximumResults;
      if (max < 1 || max > 50) throw toolError("INVALID_ARGUMENT", "maximumResults must be 1..50, got " + max, 400);
      ownerId(toolContext); // read-only, but still requires an authenticated execution context
      String q = query == null ? "" : query.trim().toLowerCase();
      String cat = category == null ? "" : category.trim();
      List<CatalogAsset> matches = new ArrayList<>();
      for (CatalogAsset a : catalog.listAll()) {
        if (!cat.isBlank() && !a.getCategory().equalsIgnoreCase(cat)) continue;
        if (!q.isBlank()) {
          String hay = (a.getName() + " " + a.getDescription() + " " + a.getTags()).toLowerCase();
          if (!hay.contains(q)) continue;
        }
        matches.add(a);
      }
      ArrayNode assets = mapper.createArrayNode();
      for (CatalogAsset a : matches.stream().limit(max).toList()) {
        ObjectNode node = mapper.createObjectNode();
        node.put("id", a.getId());
        node.put("name", a.getName());
        node.put("category", a.getCategory());
        node.put("description", a.getDescription());
        ArrayNode tags = mapper.createArrayNode();
        a.tagList().forEach(tags::add);
        node.set("tags", tags);
        ObjectNode dims = mapper.createObjectNode();
        dims.put("width", a.getWidth());
        dims.put("height", a.getHeight());
        dims.put("depth", a.getDepth());
        node.set("dimensions", dims);
        node.put("thumbnail", a.getThumbnailRef());
        node.put("license", a.getLicense());
        assets.add(node);
      }
      ObjectNode out = mapper.createObjectNode();
      out.set("assets", assets);
      out.put("count", assets.size());
      out.put("totalMatches", matches.size());
      return out.toString();
    });
  }

  // ---- 3. create_room ----

  @Tool(name = "create_room",
      description = "Build (or rebuild) a room in a scene as plain scene objects: a floor plane plus four walls, optionally a ceiling. Any previous room objects (Floor, Wall *, Ceiling) are replaced in the same revision bump.")
  public String createRoom(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "Room width in meters, > 0") double width,
      @ToolParam(description = "Room depth in meters, > 0") double depth,
      @ToolParam(description = "Room height in meters, > 0") double height,
      @ToolParam(description = "Wall thickness in meters, > 0 and less than half the smaller floor side") double wallThickness,
      @ToolParam(description = "Floor material as a #rrggbb hex color; omit for the default", required = false) String floorMaterial,
      @ToolParam(description = "Wall material as a #rrggbb hex color; omit for the default", required = false) String wallMaterial,
      @ToolParam(description = "Add a ceiling plane; default false", required = false) Boolean ceiling,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("create_room", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      JsonNode floorMat = materialNode(floorMaterial, "floorMaterial");
      JsonNode wallMat = materialNode(wallMaterial, "wallMaterial");
      SceneDomainService.RoomCreation room = domain.createRoom(id, owner, expectedRevision,
          width, depth, height, wallThickness, floorMat, wallMat, ceiling != null && ceiling);
      ArrayNode objects = mapper.createArrayNode();
      for (int i = 0; i < room.objectIds().size(); i++) {
        ObjectNode o = mapper.createObjectNode();
        o.put("id", room.objectIds().get(i).toString());
        o.put("name", room.names().get(i));
        objects.add(o);
      }
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", room.scene().getRevision());
      ObjectNode dims = mapper.createObjectNode();
      dims.put("width", width);
      dims.put("depth", depth);
      dims.put("height", height);
      dims.put("wallThickness", wallThickness);
      dims.put("ceiling", ceiling != null && ceiling);
      out.set("room", dims);
      out.set("objects", objects);
      out.set("objectIds", mapper.valueToTree(room.objectIds().stream().map(UUID::toString).toList()));
      return out.toString();
    });
  }

  // ---- 4. add_object ----

  @Tool(name = "add_object",
      description = "Add one object to a scene: either a catalog asset (assetId) or a procedural geometry (geometryType plus dimensions). Returns the object id, the applied transformation, its dimensions and the updated revision.")
  public String addObject(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "Catalog asset id from search_assets; exactly one of assetId and geometryType is required", required = false) String assetId,
      @ToolParam(description = "Procedural geometry: box, sphere, cylinder, plane or cone; exactly one of assetId and geometryType is required", required = false) String geometryType,
      @ToolParam(description = "Object name, 1..200 characters") String name,
      @ToolParam(description = "Position [x, y, z] in meters (pivot = bounding-box center)") List<Double> position,
      @ToolParam(description = "Rotation [rx, ry, rz] in radians; default [0, 0, 0]", required = false) List<Double> rotation,
      @ToolParam(description = "Scale [sx, sy, sz], each > 0; default [1, 1, 1]", required = false) List<Double> scale,
      @ToolParam(description = "Dimensions object, e.g. {\"width\": 2, \"height\": 1, \"depth\": 0.5} for a box or {\"radius\": 0.5} for a sphere; required for geometry objects, ignored for assets (catalog dimensions apply)", required = false) Map<String, Double> dimensions,
      @ToolParam(description = "Material color as a #rrggbb hex string; default #cccccc", required = false) String material,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("add_object", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      boolean hasAsset = assetId != null && !assetId.isBlank();
      boolean hasGeometry = geometryType != null && !geometryType.isBlank();
      if (hasAsset == hasGeometry)
        throw toolError("INVALID_ARGUMENT", "Exactly one of assetId and geometryType is required", 400);
      if (hasGeometry && !GEOMETRY_TYPES.contains(geometryType))
        throw toolError("INVALID_ARGUMENT", "geometryType must be one of " + GEOMETRY_TYPES + ", got '" + geometryType + "'", 400);
      if (hasGeometry && (dimensions == null || dimensions.isEmpty()))
        throw toolError("INVALID_ARGUMENT", "dimensions are required for geometry objects, e.g. {\"width\": 2, \"height\": 1, \"depth\": 0.5}", 400);
      if (name == null || name.isBlank() || name.length() > 200)
        throw toolError("INVALID_ARGUMENT", "name must be 1..200 characters", 400);
      double[] pos = requireVec3(position, "position");
      double[] rot = rotation == null ? new double[]{0, 0, 0} : requireVec3(rotation, "rotation");
      double[] scl = scale == null ? new double[]{1, 1, 1} : requireVec3(scale, "scale");
      for (double s : scl) {
        if (s <= 0) throw toolError("INVALID_ARGUMENT", "scale components must be > 0", 400);
      }

      ObjectNode obj = mapper.createObjectNode();
      obj.put("name", name);
      if (hasAsset) {
        obj.put("type", "asset");
        obj.put("assetId", assetId);
      } else {
        obj.put("type", geometryType);
      }
      obj.set("position", vec(pos));
      obj.set("rotation", vec(rot));
      obj.set("scale", vec(scl));
      if (dimensions != null && !dimensions.isEmpty()) {
        ObjectNode dims = mapper.createObjectNode();
        dimensions.forEach((k, v) -> {
          if (v == null || !Double.isFinite(v) || v <= 0)
            throw toolError("INVALID_ARGUMENT", "dimension '" + k + "' must be a finite number > 0", 400);
          dims.put(k, v);
        });
        obj.set("dimensions", dims);
      }
      if (material != null && !material.isBlank()) {
        if (!material.matches("^#[0-9a-fA-F]{6}$"))
          throw toolError("INVALID_ARGUMENT", "material must be a #rrggbb hex string, got '" + material + "'", 400);
        ObjectNode mat = mapper.createObjectNode();
        mat.put("color", material);
        mat.put("metalness", 0);
        mat.put("roughness", 0.8);
        mat.put("opacity", 1);
        obj.set("material", mat);
      }
      SceneDomainService.ObjectResult result = domain.addObject(id, owner, expectedRevision, obj);
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", result.scene().getRevision());
      out.put("objectId", result.object().path("id").asText());
      out.set("object", result.object());
      out.set("appliedTransformation", transformationOf(result.object()));
      out.set("dimensions", result.object().path("dimensions"));
      return out.toString();
    });
  }

  // ---- 5. update_object ----

  @Tool(name = "update_object",
      description = "Update one object in a scene. Only the supplied properties change; every unspecified property is preserved. Returns the updated object and the updated revision.")
  public String updateObject(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "UUID of the object") String objectId,
      @ToolParam(description = "New position [x, y, z] in meters; omit to keep", required = false) List<Double> position,
      @ToolParam(description = "New rotation [rx, ry, rz] in radians; omit to keep", required = false) List<Double> rotation,
      @ToolParam(description = "New scale [sx, sy, sz], each > 0; omit to keep", required = false) List<Double> scale,
      @ToolParam(description = "New material color as a #rrggbb hex string; omit to keep", required = false) String material,
      @ToolParam(description = "New visibility; omit to keep", required = false) Boolean visible,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("update_object", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID objId = parseUuid(objectId, "objectId");
      UUID owner = ownerId(toolContext);
      ObjectNode patch = mapper.createObjectNode();
      if (position != null) patch.set("position", vec(requireVec3(position, "position")));
      if (rotation != null) patch.set("rotation", vec(requireVec3(rotation, "rotation")));
      if (scale != null) {
        double[] scl = requireVec3(scale, "scale");
        for (double s : scl) {
          if (s <= 0) throw toolError("INVALID_ARGUMENT", "scale components must be > 0", 400);
        }
        patch.set("scale", vec(scl));
      }
      if (material != null) {
        if (!material.matches("^#[0-9a-fA-F]{6}$"))
          throw toolError("INVALID_ARGUMENT", "material must be a #rrggbb hex string, got '" + material + "'", 400);
        ObjectNode mat = mapper.createObjectNode();
        mat.put("color", material);
        patch.set("material", mat);
      }
      if (visible != null) patch.put("visible", visible);
      if (patch.isEmpty())
        throw toolError("INVALID_ARGUMENT", "At least one of position, rotation, scale, material, visible is required", 400);
      Scene scene = domain.updateObject(id, owner, expectedRevision, objId, patch);
      JsonNode updated = findById(domain.toResponse(scene).state(), objId);
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", scene.getRevision());
      out.put("objectId", objId.toString());
      out.set("object", updated);
      return out.toString();
    });
  }

  // ---- 6. remove_object ----

  @Tool(name = "remove_object",
      description = "Remove one object from a scene. Returns the removed object id and the updated revision.")
  public String removeObject(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "UUID of the object") String objectId,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("remove_object", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID objId = parseUuid(objectId, "objectId");
      UUID owner = ownerId(toolContext);
      Scene scene = domain.removeObject(id, owner, expectedRevision, objId);
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", scene.getRevision());
      out.put("removedObjectId", objId.toString());
      return out.toString();
    });
  }

  // ---- 7. validate_layout ----

  @Tool(name = "validate_layout",
      description = "Validate a scene's spatial layout: furniture collisions, objects out of bounds, invalid transformations and unsupported (floating) placements. Returns a VALID / WARNING / INVALID status, the issues with suggested corrections, and free positions for objects that need moving. This folds in the former scene.validate tool: the stored document is always schema-valid by construction, and schema validity is re-checked here too.")
  public String validateLayout(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId) {
    return guard("validate_layout", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      Scene scene = domain.get(id, owner);
      JsonNode doc = domain.toResponse(scene).state();
      List<String> schemaErrors = sceneValidator.validate(doc);
      ValidationResult spatial = validation.validate(doc);

      List<String> collisionPairs = new ArrayList<>();
      List<String> outOfBounds = new ArrayList<>();
      List<String> invalidTransforms = new ArrayList<>();
      List<String> unsupported = new ArrayList<>();
      ArrayNode issues = mapper.createArrayNode();
      for (String e : schemaErrors) {
        ObjectNode issue = mapper.createObjectNode();
        issue.put("type", "SCHEMA_VIOLATION");
        issue.put("severity", "ERROR");
        issue.set("objectIds", mapper.createArrayNode());
        issue.put("message", e);
        issue.put("suggestedCorrection", "Fix the scene document so it matches the scene schema.");
        issues.add(issue);
      }
      for (var issue : spatial.issues()) {
        ObjectNode node = mapper.createObjectNode();
        node.put("type", issue.type());
        node.put("severity", issue.severity());
        node.set("objectIds", mapper.valueToTree(issue.objectIds()));
        node.put("message", issue.message());
        node.put("suggestedCorrection", issue.suggestedCorrection());
        issues.add(node);
        switch (issue.type()) {
          case "COLLISION" -> collisionPairs.add(String.join(" <-> ", issue.objectIds()));
          case "OUT_OF_BOUNDS" -> outOfBounds.addAll(issue.objectIds());
          case "INVALID_COORDINATES", "INVALID_SCALE" -> invalidTransforms.addAll(issue.objectIds());
          case "UNSUPPORTED_PLACEMENT", "PARTIAL_SUPPORT" -> unsupported.addAll(issue.objectIds());
          default -> { /* INVALID_ASSET_REFERENCE stays in issues only */ }
        }
      }
      String status = !schemaErrors.isEmpty() ? "INVALID" : spatial.status();
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", scene.getRevision());
      out.put("status", status);
      out.put("valid", "VALID".equals(status));
      out.put("schemaValid", schemaErrors.isEmpty());
      out.set("issues", issues);
      ArrayNode suggestions = mapper.createArrayNode();
      for (var s : spatial.suggestions()) {
        ObjectNode node = mapper.createObjectNode();
        node.put("objectId", s.objectId());
        if (s.suggestedPosition() == null) node.putNull("suggestedPosition");
        else node.set("suggestedPosition", mapper.valueToTree(s.suggestedPosition()));
        node.put("reason", s.reason());
        suggestions.add(node);
      }
      out.set("suggestions", suggestions);
      out.set("collisionPairs", mapper.valueToTree(collisionPairs));
      out.set("outOfBoundsObjectIds", mapper.valueToTree(outOfBounds));
      out.set("invalidTransformationObjectIds", mapper.valueToTree(invalidTransforms));
      out.set("unsupportedPlacementObjectIds", mapper.valueToTree(unsupported));
      return out.toString();
    });
  }

  // ---- 8. save_scene ----

  @Tool(name = "save_scene",
      description = "Save a checkpoint of the current scene state: writes a new scene version row and bumps the revision server-side. Returns the checkpoint id, the new scene revision and the timestamp.")
  public String saveScene(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "Human-readable checkpoint description (max 500 characters); recorded in the call log, not stored on the version row", required = false) String description,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("save_scene", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      SceneDomainService.Checkpoint checkpoint = domain.checkpoint(id, owner, expectedRevision, description);
      ObjectNode out = mapper.createObjectNode();
      out.put("checkpointId", checkpoint.version().getId().toString());
      out.put("sceneId", id.toString());
      out.put("revision", checkpoint.scene().getRevision());
      out.put("description", description == null ? "" : description);
      out.put("createdAt", checkpoint.version().getCreatedAt().toString());
      return out.toString();
    });
  }

  // ---- 9. update_lighting ----

  @Tool(name = "update_lighting",
      description = "Update a scene's lighting: ambient and/or directional light (intensity, color, position, shadows). Only the supplied lighting fields change; every unspecified field is preserved. Returns the applied lighting and the updated revision.")
  public String updateLighting(ToolContext toolContext,
      @ToolParam(description = "UUID of the scene") String sceneId,
      @ToolParam(description = "Lighting object, e.g. {\"ambient\": {\"intensity\": 0.9, \"color\": \"#ffd9a0\"}, \"directional\": {\"intensity\": 1.0, \"color\": \"#fff2dd\", \"position\": [5, 8, 5], \"castShadow\": true}}; at least one of ambient/directional is required") Map<String, Object> lighting,
      @ToolParam(description = "Current scene revision; stale values are rejected") int expectedRevision) {
    return guard("update_lighting", sceneId, () -> {
      UUID id = parseUuid(sceneId, "sceneId");
      UUID owner = ownerId(toolContext);
      if (lighting == null || lighting.isEmpty())
        throw toolError("INVALID_ARGUMENT", "lighting is required and must be a non-empty object with ambient and/or directional", 400);
      for (String key : lighting.keySet()) {
        if (!key.equals("ambient") && !key.equals("directional"))
          throw toolError("INVALID_ARGUMENT", "lighting may only contain 'ambient' and 'directional', got '" + key + "'", 400);
        if (!(lighting.get(key) instanceof Map))
          throw toolError("INVALID_ARGUMENT", "lighting." + key + " must be an object", 400);
      }
      JsonNode lightingNode = mapper.valueToTree(lighting);
      Scene scene = domain.updateLighting(id, owner, expectedRevision, lightingNode);
      JsonNode applied = domain.toResponse(scene).state().path("lighting");
      ObjectNode out = mapper.createObjectNode();
      out.put("sceneId", id.toString());
      out.put("revision", scene.getRevision());
      out.set("lighting", applied);
      return out.toString();
    });
  }

  // ---- shared helpers ----

  /**
   * Runs a tool body, translating domain exceptions into structured MCP
   * errors and logging the call. The transport context (not the model) owns
   * the identity; the model only ever supplies scene/object arguments.
   *
   * <p>The body runs inside {@link AgentExecutionContext#runAsAgent}, so
   * the domain service's active-run guard treats every MCP tool call as
   * agent-initiated: the agent's own mutations are never blocked by its
   * own run, while human REST mutations on the same scene are rejected
   * with 409 ACTIVE_AGENT_RUN. The flag is set on the tool-execution
   * thread and the domain call happens synchronously inside it (see
   * {@link AgentExecutionContext} for the thread-safety argument).
   */
  private String guard(String tool, String sceneId, Supplier<String> body) {
    try {
      String result = AgentExecutionContext.runAsAgent(body);
      log.info("mcp tool={} sceneId={} ok", tool, sceneId);
      return result;
    } catch (McpToolException e) {
      log.warn("mcp tool={} sceneId={} error {}", tool, sceneId, e.getMessage());
      throw e;
    } catch (RuntimeException e) {
      McpToolException translated = translate(e);
      log.warn("mcp tool={} sceneId={} error {}", tool, sceneId, translated.getMessage());
      throw translated;
    }
  }

  private McpToolException translate(RuntimeException e) {
    if (e instanceof McpToolException m) return m;
    if (e instanceof ActiveAgentRunException a) {
      // Defensive: agent calls bypass the guard, so this only fires if a
      // second run's tools hit the scene while another run is active.
      ObjectNode err = mapper.createObjectNode();
      ObjectNode inner = err.putObject("error");
      inner.put("code", "ACTIVE_AGENT_RUN");
      inner.put("message", a.getMessage());
      inner.put("status", 409);
      inner.put("runId", a.getRunId().toString());
      return new McpToolException(err.toString());
    }
    if (e instanceof StaleRevisionException s) {
      ObjectNode err = mapper.createObjectNode();
      ObjectNode inner = err.putObject("error");
      inner.put("code", "STALE_REVISION");
      inner.put("message", "Stale revision: the scene has moved on; re-read it with get_scene_context and retry with the current revision");
      inner.put("status", 409);
      inner.put("currentRevision", s.getCurrentRevision());
      return new McpToolException(err.toString());
    }
    if (e instanceof NoSuchElementException) {
      return toolError("NOT_FOUND", e.getMessage(), 404);
    }
    if (e instanceof ResponseStatusException r) {
      int status = r.getStatusCode().value();
      String code = status == 400 ? "INVALID_ARGUMENT" : "REQUEST_FAILED";
      return toolError(code, r.getReason() == null ? r.getMessage() : r.getReason(), status);
    }
    if (e instanceof IllegalArgumentException) {
      return toolError("INVALID_ARGUMENT", e.getMessage(), 400);
    }
    return toolError("INTERNAL_ERROR", "Tool failed: " + e.getMessage(), 500);
  }

  /** The authenticated owner of this MCP execution: transport context first, SecurityContext fallback. */
  private UUID ownerId(ToolContext toolContext) {
    UUID fromExchange = null;
    if (toolContext != null) {
      fromExchange = McpToolUtils.getMcpExchange(toolContext)
          .map(exchange -> exchange.transportContext().get("userId"))
          .filter(UUID.class::isInstance)
          .map(UUID.class::cast)
          .orElse(null);
    }
    if (fromExchange != null) return fromExchange;
    var auth = SecurityContextHolder.getContext().getAuthentication();
    if (auth != null && auth.getPrincipal() instanceof UUID id) return id;
    throw toolError("UNAUTHENTICATED", "No authenticated user in the MCP execution context; call /mcp with a valid JWT", 401);
  }

  private UUID parseUuid(String value, String field) {
    if (value == null || value.isBlank()) throw toolError("INVALID_ARGUMENT", field + " is required", 400);
    try {
      return UUID.fromString(value.trim());
    } catch (IllegalArgumentException e) {
      throw toolError("INVALID_ARGUMENT", field + " must be a UUID, got '" + value + "'", 400);
    }
  }

  private double[] requireVec3(List<Double> values, String field) {
    if (values == null) throw toolError("INVALID_ARGUMENT", field + " is required and must be an array of 3 numbers", 400);
    if (values.size() != 3) throw toolError("INVALID_ARGUMENT", field + " must be an array of 3 numbers, got " + values.size(), 400);
    double[] out = new double[3];
    for (int i = 0; i < 3; i++) {
      Double v = values.get(i);
      if (v == null || !Double.isFinite(v))
        throw toolError("INVALID_ARGUMENT", field + " must contain only finite numbers", 400);
      out[i] = v;
    }
    return out;
  }

  private ArrayNode vec(double[] v) {
    ArrayNode a = mapper.createArrayNode();
    for (double d : v) a.add(d);
    return a;
  }

  private ObjectNode transformationOf(JsonNode object) {
    ObjectNode t = mapper.createObjectNode();
    t.set("position", object.path("position"));
    t.set("rotation", object.path("rotation"));
    t.set("scale", object.path("scale"));
    return t;
  }

  /** A material argument: a #rrggbb string, or null (domain default applies). */
  private JsonNode materialNode(String material, String field) {
    if (material == null || material.isBlank()) return null;
    if (!material.matches("^#[0-9a-fA-F]{6}$"))
      throw toolError("INVALID_ARGUMENT", field + " must be a #rrggbb hex string, got '" + material + "'", 400);
    return mapper.getNodeFactory().textNode(material);
  }

  private JsonNode findByName(JsonNode doc, String name) {
    for (JsonNode o : doc.path("objects")) {
      if (name.equals(o.path("name").asText())) return o;
    }
    return null;
  }

  private JsonNode findById(JsonNode doc, UUID objectId) {
    for (JsonNode o : doc.path("objects")) {
      if (objectId.toString().equals(o.path("id").asText())) return o;
    }
    return null;
  }

  private ObjectNode errorNode(String code, String message, int status) {
    ObjectNode err = mapper.createObjectNode();
    ObjectNode e = err.putObject("error");
    e.put("code", code);
    e.put("message", message);
    e.put("status", status);
    return err;
  }

  private McpToolException toolError(String code, String message, int status) {
    return new McpToolException(errorNode(code, message, status).toString());
  }
}

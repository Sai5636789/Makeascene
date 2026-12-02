package com.scenemind.spatial;
import com.fasterxml.jackson.databind.JsonNode;
import com.scenemind.assets.CatalogAssetService;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.scenemind.spatial.SpatialValidationDtos.Issue;
import static com.scenemind.spatial.SpatialValidationDtos.Suggestion;
import static com.scenemind.spatial.SpatialValidationDtos.ValidationResult;

/**
 * Deterministic spatial validation of a scene document (schema v1).
 *
 * <p>Every object gets a world-space axis-aligned bounding box from its
 * dimensions, position, scale, rotation and pivot (the geometric center of
 * the bounding box, per the scene contract). Checks, in order per object:
 * non-finite coordinates, invalid scales, unknown asset references,
 * out-of-bounds (outside the floor rectangle, below the floor, or
 * intersecting a wall), furniture collisions, and support (resting on the
 * floor or on another object's top face). Architectural geometry — floor,
 * walls, ceiling, window/door, or any asset in the Architecture category —
 * never takes part in furniture collisions.
 *
 * <p>Contact vs. collision: an overlap depth below {@code contactTolerance}
 * (default 0.02 m) on a face counts as contact, not a collision — furniture
 * touching the floor or resting on a table is valid. Two furniture volumes
 * intersecting beyond the tolerance on every axis is a collision.
 *
 * <p>Issue severities: ERROR issues make the scene INVALID; WARNING issues
 * (currently only partial support — an object overhanging its supporter)
 * make it WARNING when nothing worse is present. A scene with no issues is
 * VALID.
 */
@Service
public class SpatialValidationService {
  private final CatalogAssetService catalog;
  private final double contactTolerance;
  private final double gridStep;

  public SpatialValidationService(CatalogAssetService catalog,
                                  @Value("${scenemind.spatial.contact-tolerance:0.02}") double contactTolerance,
                                  @Value("${scenemind.spatial.grid-step:0.25}") double gridStep) {
    this.catalog = catalog;
    this.contactTolerance = contactTolerance;
    this.gridStep = gridStep;
  }

  /** Parsed view of one scene object, with its world-space AABB when computable. */
  public record ObjView(String id, String name, String type, String assetId,
                        double[] position, double[] rotation, double[] scale,
                        double[] halfExtents, double[] aabb, boolean architectural) {}

  /** Validates a whole scene document. Never throws for bad content: problems become issues. */
  public ValidationResult validate(JsonNode doc) {
    List<Issue> issues = new ArrayList<>();
    List<ObjView> objects = parseObjects(doc);
    Map<String, ObjView> byId = new HashMap<>();
    objects.forEach(o -> byId.put(o.id(), o));

    double[] roomBounds = roomBounds(objects); // [minX, minZ, maxX, maxZ] from the Floor, or null
    List<ObjView> walls = objects.stream().filter(o -> o.name() != null && o.name().startsWith("Wall ")).toList();
    List<ObjView> furniture = objects.stream().filter(o -> !o.architectural() && o.aabb() != null).toList();

    // Per-object checks.
    for (ObjView o : objects) {
      if (o.architectural()) continue;
      if (!allFinite(o)) {
        issues.add(error("INVALID_COORDINATES", List.of(o.id()),
            "Object '" + o.name() + "' has a non-finite coordinate, rotation, scale or dimension.",
            "Replace the non-finite number with a finite value."));
        continue;
      }
      if (o.scale()[0] <= 0 || o.scale()[1] <= 0 || o.scale()[2] <= 0) {
        issues.add(error("INVALID_SCALE", List.of(o.id()),
            "Object '" + o.name() + "' has a non-positive scale component; scales must be > 0.",
            "Set every scale component to a positive number (1 to keep the current size)."));
        continue;
      }
      if ("asset".equals(o.type()) && (o.assetId() == null || !catalog.exists(o.assetId()))) {
        issues.add(error("INVALID_ASSET_REFERENCE", List.of(o.id()),
            "Object '" + o.name() + "' references unknown asset '" + o.assetId() + "'.",
            "Pick an assetId from GET /api/v1/assets."));
        continue;
      }
      if (o.aabb() == null) continue;
      checkBounds(o, roomBounds, walls, objects, issues);
      checkSupport(o, furniture, issues);
    }

    // Pairwise furniture collisions.
    for (int i = 0; i < furniture.size(); i++) {
      for (int j = i + 1; j < furniture.size(); j++) {
        ObjView a = furniture.get(i), b = furniture.get(j);
        if (!allFinite(a) || !allFinite(b)) continue;
        if (a.scale()[0] <= 0 || a.scale()[1] <= 0 || a.scale()[2] <= 0
            || b.scale()[0] <= 0 || b.scale()[1] <= 0 || b.scale()[2] <= 0) continue;
        double[] ab = a.aabb(), bb = b.aabb();
        double ox = SpatialMath.overlapDepth(ab[0], ab[3], bb[0], bb[3]);
        double oy = SpatialMath.overlapDepth(ab[1], ab[4], bb[1], bb[4]);
        double oz = SpatialMath.overlapDepth(ab[2], ab[5], bb[2], bb[5]);
        // All three axes overlap beyond tolerance: a real volumetric collision.
        // An overlap at/below tolerance on any axis is contact (resting / touching), not a collision.
        if (ox > contactTolerance && oy > contactTolerance && oz > contactTolerance) {
          List<Double> candidate = findCandidatePositionFor(b, objects, roomBounds);
          issues.add(error("COLLISION", List.of(a.id(), b.id()),
              "Objects '" + a.name() + "' and '" + b.name() + "' intersect by "
                  + fmt(Math.min(ox, Math.min(oy, oz))) + " m.",
              "Move '" + b.name() + "' to " + formatPosition(candidate) + "."));
        }
      }
    }

    // Structured suggestions: one candidate position per object that needs moving.
    List<Suggestion> suggestions = new ArrayList<>();
    Set<String> suggested = new HashSet<>();
    for (Issue issue : issues) {
      if (!issue.type().equals("COLLISION") && !issue.type().equals("OUT_OF_BOUNDS")) continue;
      for (String objectId : issue.objectIds()) {
        if (!suggested.add(objectId)) continue;
        ObjView target = byId.get(objectId);
        if (target == null || target.architectural()) continue;
        List<Double> pos = findCandidatePositionFor(target, objects, roomBounds);
        suggestions.add(new Suggestion(objectId, pos,
            pos == null ? "No free position for '" + target.name() + "' in this room."
                : "Free position for '" + target.name() + "' without collision."));
      }
    }

    boolean hasError = issues.stream().anyMatch(i -> "ERROR".equals(i.severity()));
    boolean hasWarning = issues.stream().anyMatch(i -> "WARNING".equals(i.severity()));
    String status = hasError ? "INVALID" : hasWarning ? "WARNING" : "VALID";
    return new ValidationResult(status, issues, suggestions);
  }

  private void checkBounds(ObjView o, double[] roomBounds, List<ObjView> walls,
                           List<ObjView> all, List<Issue> issues) {
    double[] b = o.aabb();
    List<String> reasons = new ArrayList<>();
    if (roomBounds != null) {
      if (b[0] < roomBounds[0] - contactTolerance || b[3] > roomBounds[2] + contactTolerance
          || b[2] < roomBounds[1] - contactTolerance || b[5] > roomBounds[3] + contactTolerance) {
        reasons.add("extends outside the floor rectangle");
      }
    }
    if (b[1] < -contactTolerance) reasons.add("extends below the floor");
    for (ObjView wall : walls) {
      if (wall.aabb() == null) continue;
      double[] w = wall.aabb();
      double ox = SpatialMath.overlapDepth(b[0], b[3], w[0], w[3]);
      double oy = SpatialMath.overlapDepth(b[1], b[4], w[1], w[4]);
      double oz = SpatialMath.overlapDepth(b[2], b[5], w[2], w[5]);
      if (ox > contactTolerance && oy > contactTolerance && oz > contactTolerance) {
        reasons.add("intersects " + wall.name());
      }
    }
    if (!reasons.isEmpty()) {
      issues.add(error("OUT_OF_BOUNDS", List.of(o.id()),
          "Object '" + o.name() + "' " + String.join(" and ", reasons) + ".",
          "Move '" + o.name() + "' inside the room to "
              + formatPosition(findCandidatePositionFor(o, all, roomBounds)) + "."));
    }
  }

  private void checkSupport(ObjView o, List<ObjView> furniture, List<Issue> issues) {
    double[] b = o.aabb();
    if (Math.abs(b[1]) <= contactTolerance) return; // resting on the floor (y = 0)
    if (b[1] < -contactTolerance) return; // below the floor: already reported as out-of-bounds
    for (ObjView supporter : furniture) {
      if (supporter == o || supporter.aabb() == null) continue;
      double[] s = supporter.aabb();
      double gap = b[1] - s[4]; // bottom of o minus top of supporter
      if (Math.abs(gap) > contactTolerance) continue;
      boolean contained = b[0] >= s[0] - contactTolerance && b[3] <= s[3] + contactTolerance
          && b[2] >= s[2] - contactTolerance && b[5] <= s[5] + contactTolerance;
      if (contained) return; // fully supported: valid resting placement
      boolean overlaps = SpatialMath.overlapDepth(b[0], b[3], s[0], s[3]) > 0
          && SpatialMath.overlapDepth(b[2], b[5], s[2], s[5]) > 0;
      if (overlaps) {
        issues.add(new Issue("PARTIAL_SUPPORT", "WARNING", List.of(o.id(), supporter.id()),
            "Object '" + o.name() + "' rests on '" + supporter.name()
                + "' but its footprint overhangs the top face.",
            "Move '" + o.name() + "' so its footprint sits fully on '" + supporter.name() + "'."));
        return;
      }
    }
    issues.add(error("UNSUPPORTED_PLACEMENT", List.of(o.id()),
        "Object '" + o.name() + "' floats with no support below it.",
        "Lower '" + o.name() + "' onto the floor or onto another object."));
  }

  /**
   * Deterministic candidate-position search: scans a grid (gridStep, default
   * 0.25 m) inside the room bounds, rows north to south then west to east,
   * and returns the first [x, y, z] where the object rests on the floor
   * without colliding or leaving the room — or null when no such position
   * exists (including when the scene has no floor to bound the search).
   * The object itself is excluded from the collision test.
   */
  public List<Double> findCandidatePosition(JsonNode doc, JsonNode objectNode) {
    if (doc == null || objectNode == null) return null;
    List<ObjView> objects = parseObjects(doc);
    double[] roomBounds = roomBounds(objects);
    if (roomBounds == null) return null;
    ObjView moving = parseObject(objectNode);
    if (moving == null || moving.aabb() == null || !allFinite(moving)) return null;
    return findCandidatePositionFor(moving, objects, roomBounds);
  }

  List<Double> findCandidatePositionFor(ObjView moving, List<ObjView> all, double[] roomBounds) {
    if (roomBounds == null || moving.halfExtents() == null) return null;
    double[] atOrigin = SpatialMath.worldAabb(new double[]{0, 0, 0}, moving.rotation(), moving.scale(), moving.halfExtents());
    double halfX = (atOrigin[3] - atOrigin[0]) / 2.0;
    double halfZ = (atOrigin[5] - atOrigin[2]) / 2.0;
    double y = -atOrigin[1]; // pivot height that puts the bottom on the floor (y = 0)
    double minCx = roomBounds[0] + halfX, maxCx = roomBounds[2] - halfX;
    double minCz = roomBounds[1] + halfZ, maxCz = roomBounds[3] - halfZ;
    if (minCx > maxCx + 1e-9 || minCz > maxCz + 1e-9) return null; // object does not fit in the room at all
    List<ObjView> walls = all.stream().filter(o -> o.name() != null && o.name().startsWith("Wall ")).toList();
    List<ObjView> others = all.stream()
        .filter(o -> !o.architectural() && o.aabb() != null && !o.id().equals(moving.id())).toList();
    for (double z = minCz; z <= maxCz + 1e-9; z += gridStep) {
      for (double x = minCx; x <= maxCx + 1e-9; x += gridStep) {
        double cx = Math.min(x, maxCx), cz = Math.min(z, maxCz);
        double[] aabb = SpatialMath.worldAabb(new double[]{cx, y, cz}, moving.rotation(), moving.scale(), moving.halfExtents());
        if (fits(aabb, roomBounds, walls, others)) {
          return List.of(round3(cx), round3(y), round3(cz));
        }
      }
    }
    return null;
  }

  private boolean fits(double[] aabb, double[] roomBounds, List<ObjView> walls, List<ObjView> others) {
    if (aabb[0] < roomBounds[0] - contactTolerance || aabb[3] > roomBounds[2] + contactTolerance
        || aabb[2] < roomBounds[1] - contactTolerance || aabb[5] > roomBounds[3] + contactTolerance) return false;
    for (ObjView wall : walls) {
      if (wall.aabb() == null) continue;
      double[] w = wall.aabb();
      if (SpatialMath.overlapDepth(aabb[0], aabb[3], w[0], w[3]) > contactTolerance
          && SpatialMath.overlapDepth(aabb[1], aabb[4], w[1], w[4]) > contactTolerance
          && SpatialMath.overlapDepth(aabb[2], aabb[5], w[2], w[5]) > contactTolerance) return false;
    }
    for (ObjView other : others) {
      double[] b = other.aabb();
      if (SpatialMath.overlapDepth(aabb[0], aabb[3], b[0], b[3]) > contactTolerance
          && SpatialMath.overlapDepth(aabb[1], aabb[4], b[1], b[4]) > contactTolerance
          && SpatialMath.overlapDepth(aabb[2], aabb[5], b[2], b[5]) > contactTolerance) return false;
    }
    return true;
  }

  /** Floor rectangle [minX, minZ, maxX, maxZ] from the Floor plane, or null when the scene has no floor. */
  public double[] roomBounds(List<ObjView> objects) {
    for (ObjView o : objects) {
      if ("Floor".equals(o.name()) && o.aabb() != null) {
        double[] b = o.aabb();
        return new double[]{b[0], b[2], b[3], b[5]};
      }
    }
    return null;
  }

  /** Parses every object in a scene document into an ObjView (AABB null when dimensions are unusable). */
  public List<ObjView> parseObjects(JsonNode doc) {
    List<ObjView> out = new ArrayList<>();
    if (doc == null) return out;
    for (JsonNode node : doc.path("objects")) {
      ObjView o = parseObject(node);
      if (o != null) out.add(o);
    }
    return out;
  }

  ObjView parseObject(JsonNode node) {
    if (node == null || !node.isObject()) return null;
    String id = node.path("id").asText(null);
    if (id == null) return null;
    String name = node.path("name").asText("");
    String type = node.path("type").asText("");
    String assetId = node.path("assetId").asText(null);
    double[] pos = vec(node.path("position"), 0);
    double[] rot = vec(node.path("rotation"), 0);
    double[] scale = vec(node.path("scale"), 1);
    boolean architectural = isArchitectural(name, type, assetId);
    double[] half = halfExtents(type, node.path("dimensions"), assetId);
    double[] aabb = half == null ? null : SpatialMath.worldAabb(pos, rot, scale, half);
    return new ObjView(id, name, type, assetId, pos, rot, scale, half, aabb, architectural);
  }

  private double[] halfExtents(String type, JsonNode dims, String assetId) {
    switch (type) {
      case "box" -> { return new double[]{dim(dims, "width") / 2, dim(dims, "height") / 2, dim(dims, "depth") / 2}; }
      case "sphere" -> { double r = dim(dims, "radius"); return new double[]{r, r, r}; }
      case "cylinder" -> {
        double r = Math.max(dim(dims, "radiusTop"), dim(dims, "radiusBottom"));
        return new double[]{r, dim(dims, "height") / 2, r};
      }
      case "cone" -> { double r = dim(dims, "radius"); return new double[]{r, dim(dims, "height") / 2, r}; }
      // A plane's local frame is XY (zero thickness in Z), like three.js
      // PlaneGeometry: rotation -PI/2 about X lays it flat on the floor.
      case "plane" -> { return new double[]{dim(dims, "width") / 2, dim(dims, "height") / 2, 0}; }
      case "asset" -> {
        if (assetId == null || !catalog.exists(assetId)) return null;
        double[] d = catalog.dimensions(assetId);
        return new double[]{d[0] / 2, d[1] / 2, d[2] / 2};
      }
      default -> { return null; }
    }
  }

  private double dim(JsonNode dims, String field) {
    JsonNode n = dims.path(field);
    return n.isNumber() ? n.asDouble() : Double.NaN;
  }

  private double[] vec(JsonNode node, double fallback) {
    double[] v = new double[]{fallback, fallback, fallback};
    if (node != null && node.isArray()) {
      for (int i = 0; i < 3 && i < node.size(); i++) {
        if (node.get(i).isNumber()) v[i] = node.get(i).asDouble();
        else v[i] = Double.NaN;
      }
    }
    return v;
  }

  private boolean isArchitectural(String name, String type, String assetId) {
    if ("Floor".equals(name) || "Ceiling".equals(name) || (name != null && name.startsWith("Wall "))) return true;
    if ("asset".equals(type) && assetId != null && catalog.exists(assetId)) {
      return "Architecture".equals(catalog.get(assetId).getCategory());
    }
    return false;
  }

  private boolean allFinite(ObjView o) {
    for (double v : o.position()) if (!Double.isFinite(v)) return false;
    for (double v : o.rotation()) if (!Double.isFinite(v)) return false;
    for (double v : o.scale()) if (!Double.isFinite(v)) return false;
    if (o.aabb() != null) for (double v : o.aabb()) if (!Double.isFinite(v)) return false;
    return true;
  }

  private Issue error(String type, List<String> objectIds, String message, String suggestedCorrection) {
    return new Issue(type, "ERROR", objectIds, message, suggestedCorrection);
  }

  private static String fmt(double v) { return String.format("%.3f", v); }

  private static String formatPosition(List<Double> pos) {
    if (pos == null) return "no free position in this room";
    return "[" + fmt(pos.get(0)) + ", " + fmt(pos.get(1)) + ", " + fmt(pos.get(2)) + "]";
  }

  private static double round3(double v) { return Math.round(v * 1000.0) / 1000.0; }
}

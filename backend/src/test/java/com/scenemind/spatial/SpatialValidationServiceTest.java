package com.scenemind.spatial;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.util.List;
import java.util.UUID;
import static com.scenemind.spatial.SpatialValidationDtos.ValidationResult;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Service-level tests for SpatialValidationService: collision/contact
 * rules, support, bounds, invalid input, and the candidate-position search.
 * Documents are built directly (no HTTP) against the seeded catalog.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SpatialValidationServiceTest {
  @Autowired SpatialValidationService validation;
  private static final ObjectMapper M = new ObjectMapper();

  private static ObjectNode doc(ObjectNode... objects) {
    ObjectNode d = M.createObjectNode();
    d.put("sceneId", UUID.randomUUID().toString());
    d.put("schemaVersion", 1); d.put("revision", 0); d.put("name", "Test");
    d.put("units", "meters");
    ArrayNode arr = M.createArrayNode();
    for (ObjectNode o : objects) arr.add(o);
    d.set("objects", arr);
    return d;
  }

  private static ObjectNode floor(double width, double depth) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", "Floor"); o.put("type", "plane");
    o.set("position", M.createArrayNode().add(0).add(0).add(0));
    o.set("rotation", M.createArrayNode().add(-Math.PI / 2).add(0).add(0));
    o.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("width", width); dims.put("height", depth);
    o.set("dimensions", dims);
    o.set("material", mat("#9c8a70"));
    o.put("visible", true);
    return o;
  }

  private static ObjectNode wall(String name, double x, double y, double z, double w, double h, double d) {
    ObjectNode o = box(name, x, y, z, w, h, d);
    return o;
  }

  private static ObjectNode box(String name, double x, double y, double z, double w, double h, double d) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", "box");
    o.set("position", M.createArrayNode().add(x).add(y).add(z));
    o.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    o.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("width", w); dims.put("height", h); dims.put("depth", d);
    o.set("dimensions", dims);
    o.set("material", mat("#8b5a2b"));
    o.put("visible", true);
    return o;
  }

  private static ObjectNode asset(String name, String assetId, double x, double y, double z) {
    ObjectNode o = M.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name); o.put("type", "asset"); o.put("assetId", assetId);
    o.set("position", M.createArrayNode().add(x).add(y).add(z));
    o.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    o.set("scale", M.createArrayNode().add(1).add(1).add(1));
    o.set("material", mat("#cccccc"));
    o.put("visible", true);
    return o;
  }

  private static ObjectNode mat(String color) {
    ObjectNode m = M.createObjectNode();
    m.put("color", color); m.put("metalness", 0); m.put("roughness", 0.8); m.put("opacity", 1);
    return m;
  }

  private static boolean hasIssue(ValidationResult r, String type) {
    return r.issues().stream().anyMatch(i -> i.type().equals(type));
  }

  @Test
  void sofaSofaOverlapIsCollisionWithSuggestion() {
    ObjectNode sofa1 = asset("Sofa", "sofa", 0, 0.425, 0);
    ObjectNode sofa2 = asset("Sofa 2", "sofa", 0, 0.425, 0);
    ValidationResult r = validation.validate(doc(floor(10, 10), sofa1, sofa2));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "COLLISION"));
    assertFalse(r.suggestions().isEmpty());
    List<Double> pos = r.suggestions().get(0).suggestedPosition();
    assertNotNull(pos, "a free spot should exist in a 10x10 room");
    // placing the second sofa at the suggestion resolves the scene
    ((ArrayNode) sofa2.path("position")).set(0, M.getNodeFactory().numberNode(pos.get(0)));
    ((ArrayNode) sofa2.path("position")).set(1, M.getNodeFactory().numberNode(pos.get(1)));
    ((ArrayNode) sofa2.path("position")).set(2, M.getNodeFactory().numberNode(pos.get(2)));
    assertEquals("VALID", validation.validate(doc(floor(10, 10), sofa1, sofa2)).status());
  }

  @Test
  void floorContactIsValid() {
    ValidationResult r = validation.validate(doc(floor(10, 10), asset("Sofa", "sofa", 0, 0.425, 0)));
    assertEquals("VALID", r.status());
    assertTrue(r.issues().isEmpty());
  }

  @Test
  void lampOnTableIsValid() {
    ObjectNode table = box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9);
    ObjectNode lamp = asset("Floor Lamp", "floor-lamp", 0, 0.75 + 0.8, 0); // bottom on the table top
    ValidationResult r = validation.validate(doc(floor(10, 10), table, lamp));
    assertEquals("VALID", r.status(), () -> "issues: " + r.issues());
  }

  @Test
  void outOfBoundsDetected() {
    ValidationResult r = validation.validate(doc(floor(10, 10), asset("Sofa", "sofa", 100, 0.425, 0)));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "OUT_OF_BOUNDS"));
  }

  @Test
  void furnitureIntersectingWallIsOutOfBounds() {
    ObjectNode north = wall("Wall North", 0, 1.3, -5, 10.2, 2.6, 0.1);
    ValidationResult r = validation.validate(doc(floor(10, 10), north, asset("Sofa", "sofa", 0, 0.425, -4.8)));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "OUT_OF_BOUNDS"));
    assertTrue(r.issues().stream().anyMatch(i -> i.message().contains("Wall North")));
  }

  @Test
  void invalidScaleRejected() {
    ObjectNode bad = box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9);
    bad.set("scale", M.createArrayNode().add(0).add(1).add(1));
    ValidationResult r = validation.validate(doc(floor(10, 10), bad));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "INVALID_SCALE"));
  }

  @Test
  void unknownAssetRejected() {
    ValidationResult r = validation.validate(doc(floor(10, 10), asset("Mystery", "no-such-asset", 0, 0.5, 0)));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "INVALID_ASSET_REFERENCE"));
  }

  @Test
  void nonFiniteCoordinateRejected() {
    ObjectNode bad = box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9);
    ((ArrayNode) bad.path("position")).set(0, M.getNodeFactory().numberNode(Double.POSITIVE_INFINITY));
    ValidationResult r = validation.validate(doc(floor(10, 10), bad));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "INVALID_COORDINATES"));
  }

  @Test
  void floatingObjectIsUnsupported() {
    ObjectNode sphere = M.createObjectNode();
    sphere.put("id", UUID.randomUUID().toString());
    sphere.put("name", "Ball"); sphere.put("type", "sphere");
    sphere.set("position", M.createArrayNode().add(0).add(5).add(0));
    sphere.set("rotation", M.createArrayNode().add(0).add(0).add(0));
    sphere.set("scale", M.createArrayNode().add(1).add(1).add(1));
    ObjectNode dims = M.createObjectNode(); dims.put("radius", 0.3);
    sphere.set("dimensions", dims);
    sphere.set("material", mat("#0000ff"));
    sphere.put("visible", true);
    ValidationResult r = validation.validate(doc(floor(10, 10), sphere));
    assertEquals("INVALID", r.status());
    assertTrue(hasIssue(r, "UNSUPPORTED_PLACEMENT"));
  }

  @Test
  void overhangingObjectIsAWarningNotAnError() {
    ObjectNode table = box("Table", 0, 0.375, 0, 1.8, 0.75, 0.9);
    ObjectNode book = box("Book", 0.8, 1.0, 0, 0.5, 0.5, 0.5); // rests on the table, half off the edge
    ValidationResult r = validation.validate(doc(floor(10, 10), table, book));
    assertEquals("WARNING", r.status());
    assertTrue(hasIssue(r, "PARTIAL_SUPPORT"));
  }

  @Test
  void architecturalGeometryNeverCollidesWithFurniture() {
    ObjectNode window = asset("Window", "window", 0, 0.425, 0);
    ValidationResult r = validation.validate(doc(floor(10, 10), window, asset("Sofa", "sofa", 0, 0.425, 0)));
    assertFalse(hasIssue(r, "COLLISION"));
    assertEquals("VALID", r.status());
  }

  @Test
  void candidatePositionReturnsFreeSpot() {
    ObjectNode sofa1 = asset("Sofa", "sofa", 0, 0.425, 0);
    ObjectNode sofa2 = asset("Sofa 2", "sofa", 0, 0.425, 0);
    ObjectNode d = doc(floor(10, 10), sofa1);
    List<Double> pos = validation.findCandidatePosition(d, sofa2);
    assertNotNull(pos);
    assertEquals(-4.0, pos.get(0), 1e-9); // first grid point, north-west corner
    assertEquals(0.425, pos.get(1), 1e-9); // resting on the floor
    assertEquals(-4.55, pos.get(2), 1e-9);
  }

  @Test
  void candidatePositionReturnsNullInFullRoom() {
    ObjectNode slab = box("Slab", 0, 0.25, 0, 10, 0.5, 10); // covers the whole floor
    ObjectNode sofa = asset("Sofa", "sofa", 0, 0.425, 0);
    ObjectNode d = doc(floor(10, 10), slab);
    assertNull(validation.findCandidatePosition(d, sofa));
  }

  @Test
  void candidatePositionReturnsNullWithoutFloor() {
    ObjectNode sofa = asset("Sofa", "sofa", 0, 0.425, 0);
    assertNull(validation.findCandidatePosition(doc(sofa), sofa));
  }
}

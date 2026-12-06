package com.scenemind.scenes;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.assets.CatalogAssetService;
import org.springframework.stereotype.Component;
import java.util.List;
import java.util.UUID;

/**
 * The three built-in scene templates. Every template is a normal scene
 * document (schema v1, revision 0) built ONLY from the real procedural
 * asset catalog plus a room (Floor + four walls) in the exact convention
 * of {@link SceneDomainService#createRoom} — no invented assets, no
 * asset geometry hardcoded here: object dimensions and the floor-rest
 * height (height / 2) always come from {@link CatalogAssetService}.
 *
 * <p>Template scenes are ordinary scenes once seeded: they open in the
 * editor, edit, and persist with normal revisions. The seeder
 * ({@code TemplateSeeder}) persists them at revision 0; this factory only
 * builds the document, so tests can build and validate without a database
 * write beyond the catalog itself.
 */
@Component
public class SceneTemplates {
  /** One template: a stable slug for GET /api/v1/templates, the scene name, and its description. */
  public record TemplateDefinition(String slug, String name, String description) {}

  public static final List<TemplateDefinition> DEFINITIONS = List.of(
      new TemplateDefinition("modern-living-room", "Modern Living Room",
          "A 6\u00d75 m living room with a sofa, coffee table, TV, two plants and warm lighting."),
      new TemplateDefinition("professional-office", "Professional Office",
          "An 8\u00d76 m office with four desks, four chairs and a bookshelf."),
      new TemplateDefinition("minimalist-bedroom", "Minimalist Bedroom",
          "A 5\u00d74 m bedroom with a double bed, cabinet, floor lamp and plant.")
  );

  /** Project holding the template scenes for the demo user. */
  public static final String PROJECT_NAME = "Templates";

  private final CatalogAssetService catalog;
  private final ObjectMapper mapper = new ObjectMapper();

  public SceneTemplates(CatalogAssetService catalog) { this.catalog = catalog; }

  public List<TemplateDefinition> definitions() { return DEFINITIONS; }

  public TemplateDefinition definition(String slug) {
    return DEFINITIONS.stream().filter(d -> d.slug().equals(slug)).findFirst()
        .orElseThrow(() -> new IllegalArgumentException("Unknown template: " + slug));
  }

  /** Builds the full scene document for a template slug and target scene id. */
  public ObjectNode build(String slug, UUID sceneId) {
    return switch (slug) {
      case "modern-living-room" -> livingRoom(sceneId);
      case "professional-office" -> office(sceneId);
      case "minimalist-bedroom" -> bedroom(sceneId);
      default -> throw new IllegalArgumentException("Unknown template: " + slug);
    };
  }

  // ---- templates ----

  /**
   * Modern living room, 6\u00d75 m: TV against the north wall, coffee table
   * between it and the sofa, a plant in each far corner, warm lighting
   * (ambient #ffd9a0 at 0.9, directional #fff2dd).
   */
  private ObjectNode livingRoom(UUID sceneId) {
    ObjectNode doc = baseDoc(sceneId, "Modern Living Room");
    ArrayNode objects = (ArrayNode) doc.path("objects");
    addRoom(objects, 6, 5, 2.7, 0.15, "#9c8a70", "#e8e4dc");
    objects.add(asset("Television", "television", 0, -2.3, "#1a1a1a"));
    objects.add(asset("Sofa", "sofa", 0, 0.5, "#4a6fa5"));
    objects.add(asset("Coffee Table", "coffee-table", 0, -0.9, "#8b5a2b"));
    objects.add(asset("Plant Left", "indoor-plant", -2.15, -2.0, "#2e7d32"));
    objects.add(asset("Plant Right", "indoor-plant", 2.15, 1.9, "#2e7d32"));
    setWarmLighting(doc);
    return doc;
  }

  /**
   * Professional office, 8\u00d76 m: four desks in a row along the north
   * half, one chair behind each desk, bookshelf against the south wall.
   */
  private ObjectNode office(UUID sceneId) {
    ObjectNode doc = baseDoc(sceneId, "Professional Office");
    ArrayNode objects = (ArrayNode) doc.path("objects");
    addRoom(objects, 8, 6, 2.7, 0.15, "#9c8a70", "#e8e4dc");
    double[] xs = {-2.85, -0.95, 0.95, 2.85};
    for (int i = 0; i < 4; i++) {
      objects.add(asset("Desk " + (i + 1), "office-desk", xs[i], -1.5, "#9c7b54"));
      objects.add(asset("Chair " + (i + 1), "office-chair", xs[i], -0.55, "#3f3f3f"));
    }
    objects.add(asset("Bookshelf", "bookshelf", 0, 2.7, "#7a5c3e"));
    return doc;
  }

  /**
   * Minimalist bedroom, 5\u00d74 m: double bed in the north-west half,
   * cabinet against the east wall, floor lamp and plant in the south
   * corners.
   */
  private ObjectNode bedroom(UUID sceneId) {
    ObjectNode doc = baseDoc(sceneId, "Minimalist Bedroom");
    ArrayNode objects = (ArrayNode) doc.path("objects");
    addRoom(objects, 5, 4, 2.7, 0.15, "#9c8a70", "#e8e4dc");
    objects.add(asset("Bed", "bed", -0.9, -0.9, "#6b7fa3"));
    objects.add(asset("Cabinet", "cabinet", 1.8, -1.5, "#8d6e63"));
    objects.add(asset("Floor Lamp", "floor-lamp", 2.0, 1.5, "#d9c27a"));
    objects.add(asset("Plant", "indoor-plant", -2.0, 1.5, "#2e7d32"));
    return doc;
  }

  // ---- builders ----

  /** Empty scene document with the default lighting/environment (same defaults as SceneDomainService.emptySceneDoc). */
  private ObjectNode baseDoc(UUID sceneId, String name) {
    ObjectNode doc = SceneDomainService.emptySceneDoc(sceneId, name);
    return doc;
  }

  /** Warm lighting: ambient #ffd9a0 at 0.9, directional #fff2dd (same convention as the MCP update_lighting docs). */
  private void setWarmLighting(ObjectNode doc) {
    ObjectNode lighting = (ObjectNode) doc.path("lighting");
    ((ObjectNode) lighting.path("ambient")).put("color", "#ffd9a0").put("intensity", 0.9);
    ((ObjectNode) lighting.path("directional")).put("color", "#fff2dd").put("intensity", 1.0);
  }

  /**
   * Room shell in the createRoom convention (see docs/scene-schema.md):
   * Floor plane at y=0 plus Wall North/South/East/West boxes standing on
   * the floor edges. No ceiling.
   */
  private void addRoom(ArrayNode objects, double width, double depth, double height,
                       double wallThickness, String floorColor, String wallColor) {
    ObjectNode floorMat = material(floorColor);
    ObjectNode wallMat = material(wallColor);
    objects.add(roomObject("Floor", "plane", 0, 0, 0,
        new double[]{-Math.PI / 2, 0, 0}, dims(mapper.createObjectNode().put("width", width).put("height", depth)), floorMat));
    double halfH = height / 2.0;
    ObjectNode nsDims = dims(mapper.createObjectNode()
        .put("width", width + 2 * wallThickness).put("height", height).put("depth", wallThickness));
    ObjectNode ewDims = dims(mapper.createObjectNode()
        .put("width", wallThickness).put("height", height).put("depth", depth));
    objects.add(roomObject("Wall North", "box", 0, halfH, -depth / 2, new double[]{0, 0, 0}, nsDims, wallMat));
    objects.add(roomObject("Wall South", "box", 0, halfH, depth / 2, new double[]{0, 0, 0}, nsDims, wallMat));
    objects.add(roomObject("Wall East", "box", width / 2, halfH, 0, new double[]{0, 0, 0}, ewDims, wallMat));
    objects.add(roomObject("Wall West", "box", -width / 2, halfH, 0, new double[]{0, 0, 0}, ewDims, wallMat));
  }

  /**
   * One catalog asset, resting on the floor: pivot y = catalog height / 2,
   * dimensions copied from the catalog. Placement (x, z) is the layout
   * choice; the geometry always comes from the catalog.
   */
  private ObjectNode asset(String name, String assetId, double x, double z, String color) {
    double[] d = catalog.dimensions(assetId);
    ObjectNode o = mapper.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name);
    o.put("type", "asset");
    o.put("assetId", assetId);
    o.set("position", vec(x, d[1] / 2.0, z));
    o.set("rotation", vec(0, 0, 0));
    o.set("scale", vec(1, 1, 1));
    ObjectNode dims = mapper.createObjectNode();
    dims.put("width", d[0]); dims.put("height", d[1]); dims.put("depth", d[2]);
    o.set("dimensions", dims);
    o.set("material", material(color));
    o.put("visible", true);
    return o;
  }

  private ObjectNode roomObject(String name, String type, double x, double y, double z,
                                double[] rotation, ObjectNode dimensions, ObjectNode material) {
    ObjectNode o = mapper.createObjectNode();
    o.put("id", UUID.randomUUID().toString());
    o.put("name", name);
    o.put("type", type);
    o.set("position", vec(x, y, z));
    o.set("rotation", vec(rotation[0], rotation[1], rotation[2]));
    o.set("scale", vec(1, 1, 1));
    o.set("dimensions", dimensions);
    o.set("material", material);
    o.put("visible", true);
    return o;
  }

  private ObjectNode dims(ObjectNode d) { return d; }

  private ObjectNode material(String color) {
    ObjectNode m = mapper.createObjectNode();
    m.put("color", color); m.put("metalness", 0); m.put("roughness", 0.8); m.put("opacity", 1);
    return m;
  }

  private ArrayNode vec(double x, double y, double z) {
    ArrayNode a = mapper.createArrayNode();
    a.add(x); a.add(y); a.add(z);
    return a;
  }
}

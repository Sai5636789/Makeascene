package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.assets.CatalogAssetService;
import com.scenemind.common.SceneValidator;
import com.scenemind.spatial.SpatialValidationService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.annotation.Transactional;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;

/**
 * Template tests: every template builds from the real asset catalog plus
 * a room shell, and validates VALID through SpatialValidationService —
 * the build fails if any template is INVALID.
 */
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class SceneTemplatesTest {
  @Autowired SceneTemplates templates;
  @Autowired SceneValidator validator;
  @Autowired SpatialValidationService spatial;
  @Autowired CatalogAssetService catalog;

  @Test
  void threeTemplatesWithUniqueSlugsAndDescriptions() {
    List<SceneTemplates.TemplateDefinition> defs = templates.definitions();
    assertEquals(3, defs.size());
    Set<String> slugs = new HashSet<>();
    for (var def : defs) {
      assertTrue(slugs.add(def.slug()), "duplicate slug: " + def.slug());
      assertFalse(def.name().isBlank());
      assertFalse(def.description().isBlank());
    }
    assertEquals(List.of("modern-living-room", "professional-office", "minimalist-bedroom"),
        defs.stream().map(SceneTemplates.TemplateDefinition::slug).toList());
  }

  @Test
  void eachTemplateBuildsAndValidatesValid() {
    for (var def : templates.definitions()) {
      ObjectNode doc = templates.build(def.slug(), UUID.randomUUID());
      List<String> schemaErrors = validator.validate(doc);
      assertTrue(schemaErrors.isEmpty(), def.slug() + " schema errors: " + schemaErrors);
      var result = spatial.validate(doc);
      assertEquals("VALID", result.status(),
          def.slug() + " is " + result.status() + ": " + result.issues());
      assertTrue(result.issues().isEmpty(), def.slug() + " issues: " + result.issues());
    }
  }

  @Test
  void livingRoomHasSofaTableTvTwoPlantsAndWarmLighting() {
    ObjectNode doc = templates.build("modern-living-room", UUID.randomUUID());
    assertEquals(10, doc.path("objects").size()); // 5 room + sofa, coffee table, TV, 2 plants
    assertAssetNames(doc, List.of("Television", "Sofa", "Coffee Table", "Plant Left", "Plant Right"));
    assertEquals("#ffd9a0", doc.path("lighting").path("ambient").path("color").asText());
    assertEquals(0.9, doc.path("lighting").path("ambient").path("intensity").asDouble());
    assertEquals("#fff2dd", doc.path("lighting").path("directional").path("color").asText());
    assertRoom(doc, 6, 5);
  }

  @Test
  void officeHasFourDesksFourChairsAndBookshelf() {
    ObjectNode doc = templates.build("professional-office", UUID.randomUUID());
    assertEquals(14, doc.path("objects").size()); // 5 room + 4 desks + 4 chairs + bookshelf
    assertAssetNames(doc, List.of("Desk 1", "Chair 1", "Desk 2", "Chair 2",
        "Desk 3", "Chair 3", "Desk 4", "Chair 4", "Bookshelf"));
    assertRoom(doc, 8, 6);
  }

  @Test
  void bedroomHasBedCabinetLampAndPlant() {
    ObjectNode doc = templates.build("minimalist-bedroom", UUID.randomUUID());
    assertEquals(9, doc.path("objects").size()); // 5 room + bed, cabinet, floor lamp, plant
    assertAssetNames(doc, List.of("Bed", "Cabinet", "Floor Lamp", "Plant"));
    assertRoom(doc, 5, 4);
  }

  @Test
  void templatesUseOnlyCatalogAssets() {
    for (var def : templates.definitions()) {
      ObjectNode doc = templates.build(def.slug(), UUID.randomUUID());
      for (JsonNode o : doc.path("objects")) {
        if (!"asset".equals(o.path("type").asText())) continue;
        String assetId = o.path("assetId").asText();
        assertTrue(catalog.exists(assetId), def.slug() + " references unknown asset '" + assetId + "'");
        // Dimensions in the document match the catalog exactly.
        double[] d = catalog.dimensions(assetId);
        assertEquals(d[0], o.path("dimensions").path("width").asDouble(), 1e-9);
        assertEquals(d[1], o.path("dimensions").path("height").asDouble(), 1e-9);
        assertEquals(d[2], o.path("dimensions").path("depth").asDouble(), 1e-9);
        // Every asset rests on the floor: pivot y = catalog height / 2.
        assertEquals(d[1] / 2.0, o.path("position").get(1).asDouble(), 1e-9);
      }
    }
  }

  @Test
  void unknownTemplateSlugRejected() {
    assertThrows(IllegalArgumentException.class, () -> templates.build("no-such-template", UUID.randomUUID()));
  }

  private void assertAssetNames(ObjectNode doc, List<String> expected) {
    List<String> names = new java.util.ArrayList<>();
    for (JsonNode o : doc.path("objects")) {
      if ("asset".equals(o.path("type").asText())) names.add(o.path("name").asText());
    }
    assertEquals(expected, names);
  }

  /** The room shell is a Floor plane of width x depth plus the four walls. */
  private void assertRoom(ObjectNode doc, double width, double depth) {
    JsonNode floor = null;
    int walls = 0;
    for (JsonNode o : doc.path("objects")) {
      if ("Floor".equals(o.path("name").asText())) floor = o;
      if (o.path("name").asText().startsWith("Wall ")) walls++;
    }
    assertNotNull(floor, "template has no Floor");
    assertEquals(width, floor.path("dimensions").path("width").asDouble());
    assertEquals(depth, floor.path("dimensions").path("height").asDouble());
    assertEquals(4, walls);
  }
}

package com.scenemind.common;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
/** Validates a scene document against shared-contracts/scene-schema.json plus extra rules the JSON Schema cannot express. */
@Component
public class SceneValidator {
  private final JsonSchema schema;
  private final ObjectMapper mapper = new ObjectMapper();
  public SceneValidator() {
    try (InputStream in = new ClassPathResource("scene-schema.json").getInputStream()) {
      JsonSchemaFactory factory = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7);
      this.schema = factory.getSchema(in);
    } catch (Exception e) { throw new IllegalStateException("Could not load scene-schema.json", e); }
  }
  public List<String> validate(JsonNode scene) {
    List<String> errors = new ArrayList<>();
    if (scene == null || !scene.isObject()) { errors.add("scene must be a JSON object"); return errors; }
    Set<ValidationMessage> violations = schema.validate(scene);
    violations.forEach(v -> errors.add(v.getMessage()));
    if (!errors.isEmpty()) return errors;
    // Non-finite numbers (e.g. 1e999 parses to Infinity) are not expressible
    // in JSON and must never be persisted.
    checkFinite(scene, errors);
    if (!errors.isEmpty()) return errors;
    // Extra rules: asset objects must reference an assetId; scale components must be positive.
    for (JsonNode obj : scene.path("objects")) {
      String name = obj.path("name").asText("(unnamed)");
      if ("asset".equals(obj.path("type").asText()) && obj.path("assetId").asText("").isBlank())
        errors.add("object '" + name + "': assetId is required when type is 'asset'");
      for (JsonNode s : obj.path("scale")) {
        if (s.isNumber() && s.asDouble() <= 0.0) { errors.add("object '" + name + "': scale components must be positive"); break; }
      }
    }
    return errors;
  }

  private void checkFinite(JsonNode node, List<String> errors) {
    if (node.isFloatingPointNumber() && !Double.isFinite(node.asDouble())) {
      errors.add("scene contains a non-finite number");
      return;
    }
    if (node.isArray() || node.isObject()) node.forEach(child -> checkFinite(child, errors));
  }
  public JsonNode parse(String json) {
    try { return mapper.readTree(json); } catch (Exception e) { throw new IllegalArgumentException("Invalid scene JSON: " + e.getMessage()); }
  }
  public String write(JsonNode node) {
    try { return mapper.writeValueAsString(node); } catch (Exception e) { throw new IllegalStateException(e); }
  }
}

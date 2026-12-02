package com.scenemind.mcp;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.networknt.schema.JsonSchema;
import com.networknt.schema.JsonSchemaFactory;
import com.networknt.schema.SpecVersion;
import com.networknt.schema.ValidationMessage;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Component;
import java.io.InputStream;
import java.util.Set;
/** Real MCP tools, served over stdio. scene.validate checks a scene document against shared-contracts/scene-schema.json. */
@Component
public class SceneTools {
  private final JsonSchema schema;
  private final ObjectMapper mapper = new ObjectMapper();
  public SceneTools() {
    try (InputStream in = new ClassPathResource("scene-schema.json").getInputStream()) {
      this.schema = JsonSchemaFactory.getInstance(SpecVersion.VersionFlag.V7).getSchema(in);
    } catch (Exception e) { throw new IllegalStateException("Could not load scene-schema.json", e); }
  }
  @Tool(name = "ping", description = "Echo tool: replies pong with the supplied message. Use it to check the MCP server is alive.")
  public String ping(@ToolParam(description = "Message to echo back") String message) {
    return "pong: " + message;
  }
  @Tool(name = "scene.validate", description = "Validate a scene document (JSON string) against the SceneMind scene schema. Returns JSON {valid, violations[]}.")
  public String validateScene(@ToolParam(description = "The full scene document as a JSON string") String sceneJson) {
    ObjectNode out = mapper.createObjectNode();
    ArrayNode violations = mapper.createArrayNode();
    try {
      JsonNode scene = mapper.readTree(sceneJson);
      Set<ValidationMessage> msgs = schema.validate(scene);
      msgs.forEach(m -> violations.add(m.getMessage()));
      if (violations.isEmpty()) {
        for (JsonNode obj : scene.path("objects")) {
          if ("asset".equals(obj.path("type").asText()) && obj.path("assetId").asText("").isBlank())
            violations.add("object '" + obj.path("name").asText("(unnamed)") + "': assetId is required when type is 'asset'");
        }
      }
    } catch (Exception e) { violations.add("Invalid JSON: " + e.getMessage()); }
    out.put("valid", violations.isEmpty());
    out.set("violations", violations);
    return out.toString();
  }
}

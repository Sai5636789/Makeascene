package com.scenemind.agent;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.util.Iterator;
import java.util.Map;
import java.util.TreeMap;

/**
 * Validates a model's proposed tool arguments against the JSON input schema
 * the MCP server actually advertised for that tool (discovered via
 * {@code tools/list} — never a hardcoded schema). A decision that fails
 * validation is recorded as a failed tool-call attempt and is NEVER
 * executed, so the model cannot smuggle in an unknown tool, a missing
 * required argument, a wrongly typed value, or an unexpected property.
 */
public final class ToolArgumentValidator {
  private static final ObjectMapper MAPPER = new ObjectMapper();

  public record ValidationResult(boolean valid, String error) {
    public static ValidationResult ok() { return new ValidationResult(true, null); }
    public static ValidationResult fail(String error) { return new ValidationResult(false, error); }
  }

  private ToolArgumentValidator() {}

  /** Validates {@code args} against the discovered tool's input schema. */
  public static ValidationResult validate(McpAgentClient.DiscoveredTool tool, JsonNode args) {
    if (tool == null) return ValidationResult.fail("Unknown tool");
    if (args == null || !args.isObject()) {
      return ValidationResult.fail("Arguments for tool '" + tool.name() + "' must be a JSON object");
    }
    JsonNode schema = tool.inputSchema();
    if (schema == null || schema.isMissingNode() || schema.isNull()) return ValidationResult.ok();

    JsonNode required = schema.path("required");
    if (required.isArray()) {
      for (JsonNode req : required) {
        String field = req.asText();
        if (!args.hasNonNull(field)) {
          return ValidationResult.fail("Missing required argument '" + field
              + "' for tool '" + tool.name() + "'");
        }
      }
    }
    JsonNode properties = schema.path("properties");
    boolean additionalForbidden = schema.path("additionalProperties").isBoolean()
        && !schema.path("additionalProperties").asBoolean();
    Iterator<Map.Entry<String, JsonNode>> fields = args.fields();
    while (fields.hasNext()) {
      Map.Entry<String, JsonNode> field = fields.next();
      JsonNode propSchema = properties.path(field.getKey());
      if (propSchema.isMissingNode()) {
        if (additionalForbidden) {
          return ValidationResult.fail("Unknown argument '" + field.getKey()
              + "' for tool '" + tool.name() + "'");
        }
        continue;
      }
      String expected = propSchema.path("type").asText("");
      if (!expected.isBlank() && !typeMatches(expected, field.getValue())) {
        return ValidationResult.fail("Argument '" + field.getKey() + "' for tool '" + tool.name()
            + "' must be of type " + expected + ", got " + describe(field.getValue()));
      }
    }
    return ValidationResult.ok();
  }

  private static boolean typeMatches(String expected, JsonNode value) {
    return switch (expected) {
      case "string" -> value.isTextual();
      case "integer" -> value.isIntegralNumber();
      case "number" -> value.isNumber();
      case "boolean" -> value.isBoolean();
      case "array" -> value.isArray();
      case "object" -> value.isObject();
      default -> true; // unknown / union types: do not reject what we cannot check
    };
  }

  private static String describe(JsonNode value) {
    if (value.isTextual()) return "string";
    if (value.isIntegralNumber()) return "integer";
    if (value.isNumber()) return "number";
    if (value.isBoolean()) return "boolean";
    if (value.isArray()) return "array";
    if (value.isObject()) return "object";
    if (value.isNull()) return "null";
    return value.getNodeType().name();
  }

  /**
   * Canonical JSON for a set of arguments: object keys sorted recursively,
   * so the same tool + arguments always produce the same string. Used to
   * detect a repeated failed call (same tool, same arguments).
   */
  public static String canonicalize(JsonNode args) {
    try {
      return MAPPER.writeValueAsString(sort(args));
    } catch (Exception e) {
      return args == null ? "null" : args.toString();
    }
  }

  private static JsonNode sort(JsonNode node) {
    if (node.isObject()) {
      ObjectNode out = MAPPER.createObjectNode();
      TreeMap<String, JsonNode> sorted = new TreeMap<>();
      node.fields().forEachRemaining(e -> sorted.put(e.getKey(), e.getValue()));
      sorted.forEach((k, v) -> out.set(k, sort(v)));
      return out;
    }
    if (node.isArray()) {
      var arr = MAPPER.createArrayNode();
      node.forEach(child -> arr.add(sort(child)));
      return arr;
    }
    return node;
  }
}

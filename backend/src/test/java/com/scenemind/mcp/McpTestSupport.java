package com.scenemind.mcp;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

import java.time.Duration;
import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Shared helpers for the MCP integration tests: a real Spring AI MCP sync
 * client speaking Streamable HTTP to the real backend, plus REST setup via
 * MockMvc. No mocks, no direct Java calls to the tools — every tool call
 * goes over the wire.
 *
 * <p>These tests deliberately do NOT use {@code @Transactional}: the MCP
 * server handles requests on its own threads/connections, so setup data
 * must be committed to be visible there. Each test creates its own user
 * (unique email) and project and deletes the project afterwards; the user
 * row is removed via the repository in the owning test class.
 */
final class McpTestSupport {
  static final ObjectMapper M = new ObjectMapper();
  static final String[] EXPECTED_TOOLS = {
      "add_object", "create_room", "get_scene_context", "remove_object",
      "save_scene", "search_assets", "update_lighting", "update_object", "validate_layout"};

  private McpTestSupport() {}

  /** Connects a real MCP client over Streamable HTTP, with a JWT if given. */
  static McpSyncClient connect(int port, String token) {
    var builder = HttpClientStreamableHttpTransport.builder("http://[::1]:" + port)
        .endpoint("/mcp");
    if (token != null) {
      builder.httpRequestCustomizer((req, method, uri, body) ->
          req.header("Authorization", "Bearer " + token));
    }
    McpSyncClient client = McpClient.sync(builder.build())
        .requestTimeout(Duration.ofSeconds(30))
        .clientInfo(new McpSchema.Implementation("scenemind-mcp-test", "0.1.0"))
        .build();
    client.initialize();
    return client;
  }

  /** Calls a tool and returns the parsed JSON result; fails unless the call succeeded (isError=false). */
  static JsonNode callOk(McpSyncClient client, String tool, Map<String, Object> args) throws Exception {
    McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(tool, args));
    assertFalse(Boolean.TRUE.equals(result.isError()),
        tool + " unexpectedly failed: " + textOf(result));
    return M.readTree(textOf(result));
  }

  /** Calls a tool and returns the raw result (for asserting error results). */
  static McpSchema.CallToolResult callRaw(McpSyncClient client, String tool, Map<String, Object> args) {
    return client.callTool(new McpSchema.CallToolRequest(tool, args));
  }

  /** The text of the first content block of a tool result. */
  static String textOf(McpSchema.CallToolResult result) {
    assertFalse(result.content().isEmpty(), "tool result has no content");
    assertInstanceOf(McpSchema.TextContent.class, result.content().get(0));
    return ((McpSchema.TextContent) result.content().get(0)).text();
  }

  /** Parses an error tool result: asserts isError and returns the error JSON object. */
  static JsonNode assertToolError(McpSchema.CallToolResult result, String expectedCode) throws Exception {
    assertTrue(Boolean.TRUE.equals(result.isError()), "expected an error result, got: " + textOf(result));
    JsonNode error = M.readTree(textOf(result)).path("error");
    assertEquals(expectedCode, error.path("code").asText(), "error body: " + textOf(result));
    return error;
  }

  record Ctx(String token, String userId, String projectId, String sceneId) {}

  /** Registers a fresh user, creates a project and an empty scene; all committed. */
  static Ctx setupScene(MockMvc mvc, String emailPrefix) throws Exception {
    String email = emailPrefix + "-" + UUID.randomUUID() + "@test.local";
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
            .contentType("application/json")
            .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Test\"}"))
        .andExpect(status().isCreated()).andReturn();
    JsonNode reg = M.readTree(r.getResponse().getContentAsString());
    String token = reg.path("token").asText();
    String userId = reg.path("userId").asText();
    MvcResult p = mvc.perform(post("/api/v1/projects")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"MCP Test Studio\"}"))
        .andExpect(status().isCreated()).andReturn();
    String projectId = M.readTree(p.getResponse().getContentAsString()).path("id").asText();
    MvcResult s = mvc.perform(post("/api/v1/projects/" + projectId + "/scenes")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json").content("{\"name\":\"MCP Test Scene\"}"))
        .andExpect(status().isCreated()).andReturn();
    String sceneId = M.readTree(s.getResponse().getContentAsString()).path("id").asText();
    return new Ctx(token, userId, projectId, sceneId);
  }

  /** Deletes the project (cascades to its scenes and versions) via the REST API. */
  static void deleteProject(MockMvc mvc, Ctx ctx) throws Exception {
    mvc.perform(delete("/api/v1/projects/" + ctx.projectId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isNoContent());
  }

  /** GETs a scene via REST and returns the full response body. */
  static JsonNode getScene(MockMvc mvc, Ctx ctx) throws Exception {
    MvcResult r = mvc.perform(get("/api/v1/scenes/" + ctx.sceneId())
            .header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk()).andReturn();
    return M.readTree(r.getResponse().getContentAsString());
  }
}

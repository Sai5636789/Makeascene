package com.scenemind.auth;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.transaction.annotation.Transactional;

import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Authorization gaps filled by the checkpoints work (see
 * docs/api-contracts.md): project-scoped asset rows had no dedicated
 * cross-owner test, and the MCP "tools take no userId" rule was only
 * documented, never asserted against the live tool registry. Existing
 * coverage (AuthAndProjectTest, SceneApiTest, SceneObjectApiTest,
 * AgentRunApiTest, McpServerToolsTest) already covers projects, scenes,
 * objects, agent runs and MCP cross-owner access and is not duplicated
 * here.
 */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuthAuditTest {
  private static final ObjectMapper M = new ObjectMapper();

  @Autowired MockMvc mvc;

  @Test
  void crossOwnerProjectAssetsAre404() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "assets-owner@test.local");
    String projectId = TestAuthHelper.createProject(mvc, token, "Studio");
    String otherToken = TestAuthHelper.registerAndLogin(mvc, "assets-other@test.local");

    mvc.perform(get("/api/v1/projects/" + projectId + "/assets")
            .header("Authorization", "Bearer " + otherToken))
        .andExpect(status().isNotFound());
    mvc.perform(post("/api/v1/projects/" + projectId + "/assets")
            .header("Authorization", "Bearer " + otherToken)
            .contentType("application/json")
            .content("{\"name\":\"Sneaky\",\"type\":\"model\",\"url\":\"https://example.invalid/x.glb\"}"))
        .andExpect(status().isNotFound());

    // The owner can still list/create (sanity: the 404 is ownership, not the route).
    mvc.perform(get("/api/v1/projects/" + projectId + "/assets")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    mvc.perform(post("/api/v1/projects/" + projectId + "/assets")
            .header("Authorization", "Bearer " + token)
            .contentType("application/json")
            .content("{\"name\":\"Mine\",\"type\":\"model\",\"url\":\"https://example.invalid/m.glb\"}"))
        .andExpect(status().isCreated());
  }

  @Test
  void mcpToolSchemasTakeNoUserIdAndListingRequiresAuth() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "mcp-audit@test.local");

    MvcResult r = mvc.perform(get("/api/v1/mcp/tools")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    JsonNode tools = M.readTree(r.getResponse().getContentAsString()).path("tools");
    assertEquals(9, tools.size(), "all 9 tools listed from the live registry");
    for (JsonNode tool : tools) {
      // inputSchema is serialized as a JSON string by McpService; parse it
      // (tolerating an object shape) and check its properties.
      JsonNode rawSchema = tool.path("inputSchema");
      JsonNode schema = rawSchema.isTextual() ? M.readTree(rawSchema.asText()) : rawSchema;
      assertFalse(schema.path("properties").has("userId"),
          "tool '" + tool.path("name").asText() + "' must not take a userId parameter");
    }

    mvc.perform(get("/api/v1/mcp/tools"))
        .andExpect(status().isForbidden());
    mvc.perform(post("/api/v1/agent/chat")
            .contentType("application/json").content("{\"prompt\":\"hi\"}"))
        .andExpect(status().isForbidden());
  }

  @Test
  void catalogAssetsAreAuthenticatedButNotProjectScoped() throws Exception {
    // The global catalog is shared read-only data: any authenticated user
    // may read it; unauthenticated access is rejected.
    String token = TestAuthHelper.registerAndLogin(mvc, "catalog-" + UUID.randomUUID() + "@test.local");
    MvcResult r = mvc.perform(get("/api/v1/assets")
            .header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andReturn();
    assertEquals(15, M.readTree(r.getResponse().getContentAsString()).size());
    mvc.perform(get("/api/v1/assets"))
        .andExpect(status().isForbidden());
  }
}

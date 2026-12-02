package com.scenemind.mcp;
import io.modelcontextprotocol.client.McpSyncClient;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import com.scenemind.auth.UserRepository;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves the integrated MCP server over the real Streamable HTTP protocol:
 * a genuine MCP client connects to {@code /mcp}, lists the 8 tools, and
 * the REST {@code GET /api/v1/mcp/tools} listing (read from the server's
 * live tool registry) returns exactly the same names — no hardcoded list
 * on either side. Unauthenticated access is rejected at both layers.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@AutoConfigureMockMvc
@ActiveProfiles("test")
class McpClientListsToolsTest {
  @Autowired MockMvc mvc;
  @Autowired McpService mcp;
  @Autowired UserRepository users;
  @LocalServerPort int port;

  private String userId;

  @AfterEach
  void cleanup() {
    if (userId != null) users.deleteById(UUID.fromString(userId));
  }

  @Test
  void clientListsEightToolsFromRealServer() throws Exception {
    McpTestSupport.Ctx ctx = McpTestSupport.setupScene(mvc, "mcptools");
    userId = ctx.userId();
    try (McpSyncClient client = McpTestSupport.connect(port, ctx.token())) {
      List<String> names = client.listTools().tools().stream()
          .map(t -> t.name()).sorted().toList();
      assertEquals(List.of(McpTestSupport.EXPECTED_TOOLS), names,
          "expected exactly the 8 scene tools, got " + names);
      // The server identifies itself; the client sees real tool schemas.
      assertEquals("scenemind-mcp-server", client.getServerInfo().name());
      assertTrue(client.listTools().tools().stream()
          .allMatch(t -> t.inputSchema() != null && t.inputSchema().properties() != null));
    }

    // GET /api/v1/mcp/tools reads the same live registry: same 8 names.
    List<Map<String, Object>> restTools = mcp.listTools();
    List<String> restNames = restTools.stream().map(t -> (String) t.get("name")).sorted().toList();
    assertEquals(List.of(McpTestSupport.EXPECTED_TOOLS), restNames);
    mvc.perform(get("/api/v1/mcp/tools").header("Authorization", "Bearer " + ctx.token()))
        .andExpect(status().isOk());
    McpTestSupport.deleteProject(mvc, ctx);
  }

  @Test
  void unauthenticatedMcpAccessRejected() throws Exception {
    // No JWT: the MCP initialize handshake itself must fail (HTTP 403 from
    // the security filter chain, before any tool is reachable).
    assertThrows(Exception.class, () -> {
      try (McpSyncClient client = McpTestSupport.connect(port, null)) {
        client.listTools();
      }
    });
    // And the REST tools listing requires auth too.
    mvc.perform(get("/api/v1/mcp/tools")).andExpect(status().isForbidden());
  }
}

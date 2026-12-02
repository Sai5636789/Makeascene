package com.scenemind.mcp;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.scenemind.auth.JwtService;
import com.scenemind.auth.UserRepository;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.McpServerFeatures.SyncToolSpecification;
import io.modelcontextprotocol.server.transport.WebMvcStreamableServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;
import io.modelcontextprotocol.spec.McpStreamableServerTransportProvider;
import org.springframework.ai.mcp.McpToolUtils;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.servlet.function.RouterFunction;
import org.springframework.web.servlet.function.ServerResponse;

import java.util.List;
import java.util.UUID;

/**
 * The integrated MCP server: Streamable HTTP transport at {@code /mcp},
 * served by the backend itself (no separate server process or jar).
 *
 * <p>Why hand-wired: Spring AI 1.0.1 only auto-configures the SSE
 * transport, and its {@code McpServerAutoConfiguration} would otherwise
 * also build a second stdio-based server, so both auto-configurations are
 * excluded in {@code application.yml} and the server is built here from
 * the Streamable transport provider and the tool registry.
 *
 * <p>Authentication: {@code /mcp} is not permit-all — Spring Security
 * requires the same JWT as the REST API, so an unauthenticated MCP request
 * never reaches the transport. The tool handlers themselves may run on a
 * different thread than the HTTP request, so the context extractor below
 * (which runs on the request thread) captures the authenticated user id
 * into the MCP transport context; {@link SceneMcpTools} resolves the owner
 * from there. Nothing the model sends is trusted for identity: tools take
 * no {@code userId} parameter.
 */
@Configuration
public class McpServerConfig {

  @Bean
  public ToolCallbackProvider sceneToolCallbackProvider(SceneMcpTools tools) {
    return MethodToolCallbackProvider.builder().toolObjects(tools).build();
  }

  @Bean
  public WebMvcStreamableServerTransportProvider mcpStreamableTransport(
      ObjectMapper mapper, JwtService jwt, UserRepository users,
      @Value("${scenemind.mcp.endpoint:/mcp}") String endpoint) {
    return WebMvcStreamableServerTransportProvider.builder()
        .objectMapper(mapper)
        .mcpEndpoint(endpoint)
        .contextExtractor((request, context) -> {
          var copy = context.copy();
          String header = request.headers().firstHeader("Authorization");
          if (header != null) {
            String token = header.trim();
            if (token.toLowerCase().startsWith("bearer ")) token = token.substring(7).trim();
            try {
              UUID userId = jwt.parseUserId(token);
              if (users.existsById(userId)) copy.put("userId", userId);
            } catch (Exception ignored) {
              // Unauthenticated: the security filter chain already rejects
              // the request; leave the context empty so tools fail closed.
            }
          }
          return copy;
        })
        .build();
  }

  @Bean
  public RouterFunction<ServerResponse> mcpRouterFunction(
      WebMvcStreamableServerTransportProvider transport) {
    return transport.getRouterFunction();
  }

  @Bean
  public McpSyncServer mcpSyncServer(
      McpStreamableServerTransportProvider transport,
      @Qualifier("sceneToolCallbackProvider") ToolCallbackProvider tools,
      @Value("${scenemind.mcp.server-name:scenemind-mcp-server}") String name,
      @Value("${scenemind.mcp.server-version:0.1.0}") String version) {
    List<SyncToolSpecification> specs =
        McpToolUtils.toSyncToolSpecifications(tools.getToolCallbacks());
    return McpServer.sync(transport)
        .serverInfo(name, version)
        .capabilities(McpSchema.ServerCapabilities.builder().tools(true).build())
        .tools(specs)
        .build();
  }
}

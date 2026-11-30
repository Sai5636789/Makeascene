package com.scenemind.mcp;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.ServerParameters;
import io.modelcontextprotocol.client.transport.StdioClientTransport;
import io.modelcontextprotocol.spec.McpSchema;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
import java.io.File;
import java.time.Duration;
import java.util.List;
import java.util.Map;
/** Lazily spawns the built mcp-server jar over stdio and lists the tools it exposes. Created on demand so a missing jar never breaks boot. */
@Service
public class McpService {
  private final String serverJar;
  public McpService(@Value("${scenemind.mcp.server-jar}") String serverJar) { this.serverJar = serverJar; }
  public List<Map<String, Object>> listTools() {
    File jar = new File(serverJar);
    if (!jar.isFile()) throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
        "MCP server jar not built/found at " + serverJar + " — run: mvn -pl mcp-server package -DskipTests (from the repo root, or ./mvnw package in mcp-server/)");
    ServerParameters params = ServerParameters.builder(System.getProperty("java.home") + "/bin/java")
        .args("-Djava.net.preferIPv6Addresses=true", "-jar", jar.getAbsolutePath()).build();
    StdioClientTransport transport = new StdioClientTransport(params);
    try (McpSyncClient client = McpClient.sync(transport).requestTimeout(Duration.ofSeconds(15)).build()) {
      client.initialize();
      McpSchema.ListToolsResult tools = client.listTools();
      return tools.tools().stream()
          .map(t -> Map.<String, Object>of("name", t.name(), "description", t.description() == null ? "" : t.description()))
          .toList();
    } catch (ResponseStatusException e) { throw e; }
    catch (Exception e) { throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "MCP server failed: " + e.getMessage()); }
  }
}

package com.scenemind.mcp;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Lists the tools the integrated MCP server actually serves, read from the
 * live tool registry that backs the {@code /mcp} endpoint — not a hardcoded
 * list. The same {@link ToolCallbackProvider} is what
 * {@link McpServerConfig} hands to the MCP server, so this listing and the
 * {@code tools/list} response can never drift apart.
 */
@Service
public class McpService {
  private final ToolCallbackProvider provider;

  public McpService(@Qualifier("sceneToolCallbackProvider") ToolCallbackProvider provider) {
    this.provider = provider;
  }

  public List<Map<String, Object>> listTools() {
    return Arrays.stream(provider.getToolCallbacks())
        .map(ToolCallback::getToolDefinition)
        .map(def -> {
          Map<String, Object> tool = new LinkedHashMap<>();
          tool.put("name", def.name());
          tool.put("description", def.description() == null ? "" : def.description());
          tool.put("inputSchema", def.inputSchema());
          return tool;
        })
        .sorted(Comparator.comparing(t -> (String) t.get("name")))
        .toList();
  }
}

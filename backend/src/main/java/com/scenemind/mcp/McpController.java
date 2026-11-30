package com.scenemind.mcp;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import java.util.List;
import java.util.Map;
@RestController
@RequestMapping("/api/v1/mcp")
public class McpController {
  private final McpService mcp;
  public McpController(McpService mcp) { this.mcp = mcp; }
  @GetMapping("/tools")
  public Map<String, Object> tools() { return Map.of("tools", mcp.listTools()); }
}

package com.scenemind.mcp;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import java.util.List;
import java.util.Map;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
@ActiveProfiles("test")
class McpClientListsToolsTest {
  @Autowired McpService mcp;
  @Test
  void clientListsServerTools() {
    List<Map<String, Object>> tools = mcp.listTools();
    List<String> names = tools.stream().map(t -> (String) t.get("name")).toList();
    assertTrue(names.contains("scene.validate"), "expected scene.validate in " + names);
    assertTrue(names.contains("ping"), "expected ping in " + names);
  }
}

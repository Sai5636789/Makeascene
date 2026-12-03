package com.scenemind;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import static org.junit.jupiter.api.Assertions.*;
@SpringBootTest
@ActiveProfiles("test")
class FlywayMigrationTest {
  @Autowired JdbcTemplate jdbc;
  @Test
  void allTablesExist() {
    for (String t : new String[]{"users","projects","scenes","assets","scene_versions","agent_runs","agent_tool_calls"}) {
      Integer n = jdbc.queryForObject("SELECT COUNT(*) FROM information_schema.tables WHERE table_name = ?", Integer.class, t);
      assertEquals(1, n, "missing table " + t);
    }
    Integer applied = jdbc.queryForObject("SELECT COUNT(*) FROM flyway_schema_history WHERE success = true", Integer.class);
    assertTrue(applied >= 1, "no successful Flyway migration recorded");
    // scenes.state is JSONB
    String type = jdbc.queryForObject(
        "SELECT data_type FROM information_schema.columns WHERE table_name='scenes' AND column_name='state'", String.class);
    assertEquals("jsonb", type);
    // V3 agent-run tracking columns (async orchestrator)
    for (String c : new String[]{"summary", "error", "started_at", "finished_at", "duration_ms", "tool_call_count"}) {
      Integer n = jdbc.queryForObject(
          "SELECT COUNT(*) FROM information_schema.columns WHERE table_name='agent_runs' AND column_name=?", Integer.class, c);
      assertEquals(1, n, "missing agent_runs column " + c);
    }
    for (String c : new String[]{"status", "duration_ms", "error"}) {
      Integer n = jdbc.queryForObject(
          "SELECT COUNT(*) FROM information_schema.columns WHERE table_name='agent_tool_calls' AND column_name=?", Integer.class, c);
      assertEquals(1, n, "missing agent_tool_calls column " + c);
    }
  }
}

package com.scenemind.common;
import org.flywaydb.core.Flyway;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.RestClient;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
@RestController
@RequestMapping("/api/v1/health")
public class HealthController {
  private final JdbcTemplate jdbc;
  private final StringRedisTemplate redis;
  private final Flyway flyway;
  private final String ollamaBaseUrl;
  public HealthController(JdbcTemplate jdbc, StringRedisTemplate redis, Flyway flyway,
                          @Value("${spring.ai.ollama.base-url}") String ollamaBaseUrl) {
    this.jdbc = jdbc; this.redis = redis; this.flyway = flyway; this.ollamaBaseUrl = ollamaBaseUrl;
  }
  @GetMapping
  public Map<String, Object> health() {
    Map<String, Object> out = new LinkedHashMap<>();
    boolean ok = true;
    String pg = check(() -> jdbc.queryForObject("SELECT 1", Integer.class));
    String rd = check(() -> { redis.getConnectionFactory().getConnection().ping(); return "PONG"; });
    String fw = check(() -> { flyway.info().current(); return "migrated"; });
    String ol = ollamaStatus();
    out.put("status", "UP".equals(pg) && "UP".equals(rd) ? "UP" : "DEGRADED");
    out.put("postgres", pg); out.put("redis", rd); out.put("flyway", fw); out.put("ollama", ol);
    return out;
  }
  private String check(java.util.function.Supplier<Object> fn) {
    try { fn.get(); return "UP"; } catch (Exception e) { return "DOWN: " + root(e); }
  }
  private String ollamaStatus() {
    try {
      RestClient.create().get().uri(ollamaBaseUrl + "/api/tags")
          .retrieve().toBodilessEntity();
      return "UP";
    } catch (Exception e) {
      return "DOWN: Ollama unreachable at " + ollamaBaseUrl + " (" + root(e) + ") — Ollama is not installed in this VM; install on host and pull qwen2.5:7b";
    }
  }
  private static String root(Exception e) {
    Throwable t = e; while (t.getCause() != null) t = t.getCause();
    String m = t.getMessage();
    return m == null ? t.getClass().getSimpleName() : m;
  }
}

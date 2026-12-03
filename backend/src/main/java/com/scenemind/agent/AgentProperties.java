package com.scenemind.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * Agent-run tuning, bound from {@code scenemind.agent.*} in
 * {@code application.yml} (all overridable by env vars). Ollama's own
 * settings stay under {@code spring.ai.ollama} — they are not duplicated
 * here. The MCP base URL is the backend's own {@code /mcp}: the agent
 * talks to the integrated MCP server over real Streamable HTTP, with the
 * calling user's JWT as the Bearer token (per-run client).
 */
@ConfigurationProperties(prefix = "scenemind.agent")
public class AgentProperties {

  /** Hard cap on tool calls (executed + validation-rejected attempts) per run. */
  private int maxToolCalls = 25;

  /** Hard cap on LLM turns per run (each turn is one model decision). */
  private int maxIterations = 25;

  /** Overall wall-clock budget per run; exceeded → FAILED with a timeout error. */
  private Duration runTimeout = Duration.ofSeconds(300);

  /** Base URL of the backend serving /mcp (no trailing path). */
  private String mcpBaseUrl = "http://[::1]:8080";

  /** How many validation rounds (validate_layout + corrections) a run may attempt. */
  private int maxValidationRounds = 3;

  public int getMaxToolCalls() { return maxToolCalls; }
  public void setMaxToolCalls(int maxToolCalls) { this.maxToolCalls = maxToolCalls; }
  public int getMaxIterations() { return maxIterations; }
  public void setMaxIterations(int maxIterations) { this.maxIterations = maxIterations; }
  public Duration getRunTimeout() { return runTimeout; }
  public void setRunTimeout(Duration runTimeout) { this.runTimeout = runTimeout; }
  public String getMcpBaseUrl() { return mcpBaseUrl; }
  public void setMcpBaseUrl(String mcpBaseUrl) { this.mcpBaseUrl = mcpBaseUrl; }
  public int getMaxValidationRounds() { return maxValidationRounds; }
  public void setMaxValidationRounds(int maxValidationRounds) { this.maxValidationRounds = maxValidationRounds; }
}

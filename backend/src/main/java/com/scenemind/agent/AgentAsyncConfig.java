package com.scenemind.agent;

import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableAsync;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.Executor;

/**
 * Agent runs execute asynchronously on a dedicated pool (never on the
 * request thread, and never on Spring's default {@code SimpleAsyncTaskExecutor},
 * which would spawn an unbounded thread per run). The pool is small and
 * bounded on purpose: runs are long-lived (LLM + MCP round-trips) and the
 * model is a single local Ollama instance, so more than a couple of
 * concurrent runs would queue behind the model anyway.
 */
@Configuration
@EnableAsync
@EnableConfigurationProperties(AgentProperties.class)
public class AgentAsyncConfig {

  public static final String AGENT_RUN_EXECUTOR = "agentRunExecutor";

  @Bean(name = AGENT_RUN_EXECUTOR)
  public Executor agentRunExecutor() {
    ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
    executor.setCorePoolSize(2);
    executor.setMaxPoolSize(4);
    executor.setQueueCapacity(10);
    executor.setThreadNamePrefix("agent-run-");
    // Daemon threads: agent runs are background work and must never keep
    // the JVM alive after the server (or a test run) shuts down.
    executor.setDaemon(true);
    executor.setWaitForTasksToCompleteOnShutdown(true);
    executor.setAwaitTerminationSeconds(30);
    executor.initialize();
    return executor;
  }
}

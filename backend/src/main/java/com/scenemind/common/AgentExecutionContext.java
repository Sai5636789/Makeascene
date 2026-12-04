package com.scenemind.common;

import java.util.function.Supplier;

/**
 * Marks code running on behalf of the agent, so the active-run guard in
 * {@link com.scenemind.scenes.SceneDomainService} can tell an agent
 * mutation apart from a human one.
 *
 * <p>Why a thread-local context instead of a boolean threaded through every
 * domain method: the domain service has ten mutation methods with stable
 * public signatures shared by the REST controllers, the MCP tools and the
 * tests. Threading a flag through all of them would churn every call site
 * and let a single forgotten flag silently break agent runs. Instead the
 * flag is set in exactly two funnels — {@link
 * com.scenemind.mcp.SceneMcpTools#guard} (every MCP tool call, agent or
 * read-only, runs through it) and the pre/post-run checkpoints in
 * {@link com.scenemind.agent.AgentRunService} — and cleared in a
 * {@code finally} block, so it can never leak onto a reused pooled thread.
 *
 * <p>Thread-safety argument: the flag is set and read on the same thread.
 * An MCP tool method executes synchronously on its tool-execution thread
 * (Spring AI's sync MCP server invokes the method by reflection and the
 * domain call happens inside that invocation — no hop in between), and an
 * agent-run checkpoint runs synchronously on the agent executor thread.
 * If the flag ever failed to propagate, the failure mode is fail-closed:
 * the agent call is rejected with 409 ACTIVE_AGENT_RUN (visible, the run
 * fails loudly) instead of silently racing a human edit.
 *
 * <p>Human REST calls never set this flag, so they always take the guarded
 * path.
 */
public final class AgentExecutionContext {
  private static final ThreadLocal<Boolean> AGENT_CALL = ThreadLocal.withInitial(() -> Boolean.FALSE);

  private AgentExecutionContext() {}

  /** Runs {@code body} as an agent-initiated call; always clears the flag afterwards. */
  public static <T> T runAsAgent(Supplier<T> body) {
    AGENT_CALL.set(Boolean.TRUE);
    try {
      return body.get();
    } finally {
      AGENT_CALL.remove();
    }
  }

  /** True when the current thread is executing an agent-initiated call. */
  public static boolean isAgentCall() {
    return Boolean.TRUE.equals(AGENT_CALL.get());
  }
}

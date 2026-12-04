package com.scenemind.realtime;

/**
 * The complete set of real-time event types. Exactly these 14 types exist;
 * no simulated progress or heartbeat types are emitted. Agent and tool
 * events go to the agent topic, {@link #VALIDATION_COMPLETED} to the
 * validation topic, everything else to the scene topic (see
 * {@link SceneEvent#topicFor(SceneEventType, java.util.UUID)}).
 */
public enum SceneEventType {
  AGENT_STARTED,
  AGENT_COMPLETED,
  AGENT_FAILED,
  AGENT_CANCELLED,
  TOOL_STARTED,
  TOOL_COMPLETED,
  TOOL_FAILED,
  OBJECT_ADDED,
  OBJECT_UPDATED,
  OBJECT_REMOVED,
  SCENE_UPDATED,
  VALIDATION_COMPLETED,
  SCENE_SAVED,
  VERSION_RESTORED;

  /** True for the agent-lifecycle types (AGENT_*). */
  public boolean isAgentEvent() {
    return name().startsWith("AGENT_");
  }

  /** True for the per-tool-call types (TOOL_*). */
  public boolean isToolEvent() {
    return name().startsWith("TOOL_");
  }
}

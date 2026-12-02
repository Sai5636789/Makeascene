package com.scenemind.mcp;

/**
 * A structured MCP tool failure. The message is a JSON error object
 * ({@code {"error": {"code", "message", "status", ...}}}); Spring AI turns
 * a thrown exception into a {@code CallToolResult} with
 * {@code isError=true}, so the client receives the structured error as the
 * tool result content.
 */
public class McpToolException extends RuntimeException {
  public McpToolException(String jsonError) {
    super(jsonError);
  }
}

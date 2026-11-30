package com.scenemind.agent;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.ollama.OllamaChatModel;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;
/**
 * Chat path to Ollama via Spring AI. Ollama is NOT present in this VM (no binary,
 * nothing listening on :11434), so every call currently fails soft with a 503 and
 * a clear message instead of breaking the rest of the backend. Verified on Sai's
 * Mac once Ollama + qwen2.5:7b are installed there.
 */
@Service
public class AgentService {
  private final ChatClient chatClient;
  public AgentService(OllamaChatModel chatModel) { this.chatClient = ChatClient.builder(chatModel).build(); }
  public String chat(String prompt) {
    try {
      return chatClient.prompt().user(prompt).call().content();
    } catch (Exception e) {
      throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE,
          "Ollama is unavailable (model qwen2.5:7b, base URL from OLLAMA_BASE_URL). " +
          "Install Ollama on the host and pull the model; see README. Cause: " + rootMessage(e));
    }
  }
  private static String rootMessage(Exception e) {
    Throwable t = e; while (t.getCause() != null) t = t.getCause();
    return t.getMessage() == null ? t.getClass().getSimpleName() : t.getMessage();
  }
}

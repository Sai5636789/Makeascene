package com.scenemind.agent;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import org.springframework.web.bind.annotation.*;
import java.util.Map;
@RestController
@RequestMapping("/api/v1/agent")
public class AgentController {
  private final AgentService agent;
  public AgentController(AgentService agent) { this.agent = agent; }
  public record ChatRequest(@NotBlank String prompt) {}
  @PostMapping("/chat")
  public Map<String, String> chat(@Valid @RequestBody ChatRequest req) {
    return Map.of("reply", agent.chat(req.prompt()));
  }
}

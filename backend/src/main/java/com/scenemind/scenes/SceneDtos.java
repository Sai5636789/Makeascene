package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
public class SceneDtos {
  public record CreateRequest(@NotBlank @Size(max = 200) String name) {}
  public record SceneResponse(UUID id, UUID projectId, String name, int revision, JsonNode state, Instant createdAt, Instant updatedAt) {}
}

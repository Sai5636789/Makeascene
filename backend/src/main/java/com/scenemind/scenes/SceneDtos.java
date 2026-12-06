package com.scenemind.scenes;
import com.fasterxml.jackson.databind.JsonNode;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
public class SceneDtos {
  public record CreateRequest(@NotBlank @Size(max = 200) String name) {}
  public record SceneResponse(UUID id, UUID projectId, String name, int revision, JsonNode state, Instant createdAt, Instant updatedAt) {}
  public record ObjectMutationResponse(JsonNode object, UUID sceneId, int revision) {}
  public record RemoveObjectResponse(UUID removedId, UUID sceneId, int revision) {}
  public record RoomDims(double width, double depth, double height, double wallThickness, boolean ceiling) {}
  public record RoomResponse(java.util.List<UUID> objectIds, java.util.List<String> names,
                             RoomDims room, UUID sceneId, int revision) {}
  /** One checkpoint (scene version) as listed by GET .../versions: metadata only, never the full state. */
  public record VersionResponse(UUID id, UUID sceneId, int revision, int objectCount, Instant createdAt) {}
  /** One built-in template as listed by GET /api/v1/templates: {@code id} is the stable template slug. */
  public record TemplateResponse(String id, String name, String description, UUID sceneId, UUID projectId) {}
}

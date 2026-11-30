package com.scenemind.projects;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.UUID;
public class ProjectDtos {
  public record CreateRequest(@NotBlank @Size(max = 200) String name, String description) {}
  public record UpdateRequest(@NotBlank @Size(max = 200) String name, String description) {}
  public record ProjectResponse(UUID id, UUID ownerId, String name, String description, Instant createdAt, Instant updatedAt) {
    public static ProjectResponse from(Project p) { return new ProjectResponse(p.getId(), p.getOwnerId(), p.getName(), p.getDescription(), p.getCreatedAt(), p.getUpdatedAt()); }
  }
}

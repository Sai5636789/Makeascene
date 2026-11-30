package com.scenemind.projects;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "projects")
public class Project {
  @Id private UUID id = UUID.randomUUID();
  @Column(name = "owner_id", nullable = false) private UUID ownerId;
  @Column(nullable = false) private String name;
  private String description;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
  @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
  public UUID getId() { return id; } public void setId(UUID id) { this.id = id; }
  public UUID getOwnerId() { return ownerId; } public void setOwnerId(UUID o) { this.ownerId = o; }
  public String getName() { return name; } public void setName(String n) { this.name = n; }
  public String getDescription() { return description; } public void setDescription(String d) { this.description = d; }
  public Instant getCreatedAt() { return createdAt; } public Instant getUpdatedAt() { return updatedAt; }
  public void touch() { this.updatedAt = Instant.now(); }
}

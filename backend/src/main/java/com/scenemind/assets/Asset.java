package com.scenemind.assets;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "assets")
public class Asset {
  @Id private UUID id = UUID.randomUUID();
  @Column(name = "project_id", nullable = false) private UUID projectId;
  @Column(nullable = false) private String name;
  @Column(nullable = false) private String type;
  private String url;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
  @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
  public UUID getId() { return id; }
  public UUID getProjectId() { return projectId; } public void setProjectId(UUID p) { this.projectId = p; }
  public String getName() { return name; } public void setName(String n) { this.name = n; }
  public String getType() { return type; } public void setType(String t) { this.type = t; }
  public String getUrl() { return url; } public void setUrl(String u) { this.url = u; }
  public Instant getCreatedAt() { return createdAt; }
}

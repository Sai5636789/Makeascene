package com.scenemind.scenes;
import jakarta.persistence.*;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "scenes")
public class Scene {
  @Id private UUID id = UUID.randomUUID();
  @Column(name = "project_id", nullable = false) private UUID projectId;
  @Column(nullable = false) private String name;
  @Column(name = "state", nullable = false, columnDefinition = "jsonb")
  @JdbcTypeCode(SqlTypes.JSON)
  private String state;
  @Column(nullable = false) private int revision = 0;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
  @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
  public UUID getId() { return id; } public void setId(UUID id) { this.id = id; }
  public UUID getProjectId() { return projectId; } public void setProjectId(UUID p) { this.projectId = p; }
  public String getName() { return name; } public void setName(String n) { this.name = n; }
  public String getState() { return state; } public void setState(String s) { this.state = s; }
  public int getRevision() { return revision; } public void setRevision(int r) { this.revision = r; }
  public Instant getCreatedAt() { return createdAt; } public Instant getUpdatedAt() { return updatedAt; }
  public void touch() { this.updatedAt = Instant.now(); }
}

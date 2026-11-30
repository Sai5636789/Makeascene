package com.scenemind.scenes;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "scene_versions")
public class SceneVersion {
  @Id private UUID id = UUID.randomUUID();
  @Column(name = "scene_id", nullable = false) private UUID sceneId;
  @Column(nullable = false) private int revision;
  @Column(name = "state", nullable = false, columnDefinition = "jsonb") private String state;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
  public UUID getId() { return id; }
  public UUID getSceneId() { return sceneId; } public void setSceneId(UUID s) { this.sceneId = s; }
  public int getRevision() { return revision; } public void setRevision(int r) { this.revision = r; }
  public String getState() { return state; } public void setState(String s) { this.state = s; }
  public Instant getCreatedAt() { return createdAt; }
}

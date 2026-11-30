package com.scenemind.auth;
import jakarta.persistence.*;
import java.time.Instant;
import java.util.UUID;
@Entity @Table(name = "users")
public class User {
  @Id private UUID id = UUID.randomUUID();
  @Column(nullable = false, unique = true) private String email;
  @Column(name = "password_hash", nullable = false) private String passwordHash;
  @Column(name = "display_name") private String displayName;
  @Column(name = "created_at", nullable = false) private Instant createdAt = Instant.now();
  @Column(name = "updated_at", nullable = false) private Instant updatedAt = Instant.now();
  public UUID getId() { return id; } public void setId(UUID id) { this.id = id; }
  public String getEmail() { return email; } public void setEmail(String e) { this.email = e; }
  public String getPasswordHash() { return passwordHash; } public void setPasswordHash(String h) { this.passwordHash = h; }
  public String getDisplayName() { return displayName; } public void setDisplayName(String d) { this.displayName = d; }
  public Instant getCreatedAt() { return createdAt; } public Instant getUpdatedAt() { return updatedAt; }
}

package com.scenemind.auth;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.util.UUID;
public class AuthDtos {
  public record RegisterRequest(@Email @NotBlank String email, @NotBlank @Size(min = 8, max = 100) String password, String displayName) {}
  public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}
  public record AuthResponse(String token, UUID userId, String email, String displayName) {}
  public record UserResponse(UUID id, String email, String displayName) {
    public static UserResponse from(User u) { return new UserResponse(u.getId(), u.getEmail(), u.getDisplayName()); }
  }
}

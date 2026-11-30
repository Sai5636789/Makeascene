package com.scenemind.auth;
import jakarta.validation.Valid;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.*;
import java.util.NoSuchElementException;
import java.util.UUID;
@RestController
@RequestMapping("/api/v1/auth")
public class AuthController {
  private final AuthService service;
  private final UserRepository users;
  public AuthController(AuthService service, UserRepository users) { this.service = service; this.users = users; }
  @PostMapping("/register")
  @ResponseStatus(HttpStatus.CREATED)
  public AuthDtos.AuthResponse register(@Valid @RequestBody AuthDtos.RegisterRequest req) { return service.register(req); }
  @PostMapping("/login")
  public AuthDtos.AuthResponse login(@Valid @RequestBody AuthDtos.LoginRequest req) { return service.login(req); }
  @GetMapping("/me")
  public AuthDtos.UserResponse me(@RequestAttribute("userId") UUID userId) {
    return AuthDtos.UserResponse.from(users.findById(userId).orElseThrow(() -> new NoSuchElementException("User not found")));
  }
}

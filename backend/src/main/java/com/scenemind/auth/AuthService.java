package com.scenemind.auth;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
@Service
public class AuthService {
  private final UserRepository users;
  private final PasswordEncoder encoder;
  private final JwtService jwt;
  public AuthService(UserRepository users, PasswordEncoder encoder, JwtService jwt) { this.users = users; this.encoder = encoder; this.jwt = jwt; }
  @Transactional
  public AuthDtos.AuthResponse register(AuthDtos.RegisterRequest req) {
    if (users.existsByEmail(req.email())) throw new ResponseStatusException(HttpStatus.CONFLICT, "Email already registered");
    User u = new User();
    u.setEmail(req.email().toLowerCase());
    u.setPasswordHash(encoder.encode(req.password()));
    u.setDisplayName(req.displayName() == null || req.displayName().isBlank() ? req.email() : req.displayName());
    users.save(u);
    return new AuthDtos.AuthResponse(jwt.generate(u), u.getId(), u.getEmail(), u.getDisplayName());
  }
  public AuthDtos.AuthResponse login(AuthDtos.LoginRequest req) {
    User u = users.findByEmail(req.email().toLowerCase())
        .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials"));
    if (!encoder.matches(req.password(), u.getPasswordHash()))
      throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Invalid credentials");
    return new AuthDtos.AuthResponse(jwt.generate(u), u.getId(), u.getEmail(), u.getDisplayName());
  }
}

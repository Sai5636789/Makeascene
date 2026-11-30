package com.scenemind.auth;
import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Date;
import java.util.UUID;
@Service
public class JwtService {
  private final SecretKey key;
  private final long ttlHours;
  public JwtService(@Value("${scenemind.jwt.secret}") String secret, @Value("${scenemind.jwt.ttl-hours:8}") long ttlHours) {
    this.key = Keys.hmacShaKeyFor(secret.getBytes(StandardCharsets.UTF_8));
    this.ttlHours = ttlHours;
  }
  public String generate(User user) {
    Instant now = Instant.now();
    return Jwts.builder().subject(user.getId().toString()).claim("email", user.getEmail())
        .issuedAt(Date.from(now)).expiration(Date.from(now.plusSeconds(ttlHours * 3600)))
        .signWith(key).compact();
  }
  public UUID parseUserId(String token) {
    Claims c = Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
    return UUID.fromString(c.getSubject());
  }
}

package com.scenemind.realtime;
import com.scenemind.auth.JwtService;
import com.scenemind.auth.UserRepository;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.config.ChannelRegistration;
import org.springframework.messaging.simp.config.MessageBrokerRegistry;
import org.springframework.messaging.simp.stomp.StompCommand;
import org.springframework.messaging.simp.stomp.StompHeaderAccessor;
import org.springframework.messaging.support.ChannelInterceptor;
import org.springframework.messaging.support.MessageHeaderAccessor;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.web.socket.config.annotation.EnableWebSocketMessageBroker;
import org.springframework.web.socket.config.annotation.StompEndpointRegistry;
import org.springframework.web.socket.config.annotation.WebSocketMessageBrokerConfigurer;
import java.util.List;
import java.util.UUID;
/** STOMP endpoint /ws. CONNECT must carry `Authorization: Bearer <jwt>` (whitespace trimmed); unauthenticated CONNECT is rejected. No business events on Day 1 — handshake only. */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
  private final JwtService jwt;
  private final UserRepository users;
  public WebSocketConfig(JwtService jwt, UserRepository users) { this.jwt = jwt; this.users = users; }
  @Override
  public void registerStompEndpoints(StompEndpointRegistry registry) {
    registry.addEndpoint("/ws").setAllowedOriginPatterns("*");
    registry.addEndpoint("/ws").setAllowedOriginPatterns("*").withSockJS();
  }
  @Override
  public void configureMessageBroker(MessageBrokerRegistry registry) {
    registry.enableSimpleBroker("/topic");
    registry.setApplicationDestinationPrefixes("/app");
  }
  @Override
  public void configureClientInboundChannel(ChannelRegistration registration) {
    registration.interceptors(new ChannelInterceptor() {
      @Override
      public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor != null && StompCommand.CONNECT.equals(accessor.getCommand())) {
          String header = accessor.getFirstNativeHeader("Authorization");
          if (header == null) throw new IllegalArgumentException("Missing Authorization header on STOMP CONNECT");
          String token = header.trim();
          if (token.toLowerCase().startsWith("bearer ")) token = token.substring(7).trim();
          UUID userId;
          try { userId = jwt.parseUserId(token); }
          catch (Exception e) { throw new IllegalArgumentException("Invalid JWT on STOMP CONNECT"); }
          if (!users.existsById(userId)) throw new IllegalArgumentException("Unknown user on STOMP CONNECT");
          accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
        }
        return message;
      }
    });
  }
}

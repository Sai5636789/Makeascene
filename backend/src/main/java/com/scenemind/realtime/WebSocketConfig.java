package com.scenemind.realtime;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.scenemind.auth.JwtService;
import com.scenemind.auth.UserRepository;
import com.scenemind.projects.ProjectService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.annotation.Configuration;
import org.springframework.messaging.Message;
import org.springframework.messaging.MessageChannel;
import org.springframework.messaging.simp.SimpMessagingTemplate;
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
import java.util.NoSuchElementException;
import java.util.UUID;
/**
 * STOMP endpoint /ws. CONNECT must carry `Authorization: Bearer <jwt>`
 * (whitespace trimmed); unauthenticated CONNECT is rejected.
 *
 * <p>Topics (see docs/websocket-events.md):
 * <ul>
 *   <li>{@code /topic/projects/{projectId}/scene-events} — object/scene/version events</li>
 *   <li>{@code /topic/projects/{projectId}/agent-events} — agent-run and tool-call events</li>
 *   <li>{@code /topic/projects/{projectId}/validation-events} — validation results</li>
 *   <li>{@code /user/queue/errors} — per-user error messages (e.g. a rejected subscription)</li>
 * </ul>
 *
 * <p><b>Subscription authorization:</b> a SUBSCRIBE to
 * {@code /topic/projects/{id}/...} is allowed only when the authenticated
 * user owns that project. Otherwise the subscription is dropped (it is
 * never registered with the broker, so no events are delivered) and an
 * error message is sent to the subscriber's {@code /user/queue/errors}.
 * The broker's {@code /queue} destination is enabled for that purpose.
 * Unauthenticated CONNECT is rejected as before.
 */
@Configuration
@EnableWebSocketMessageBroker
public class WebSocketConfig implements WebSocketMessageBrokerConfigurer {
  private static final Logger log = LoggerFactory.getLogger(WebSocketConfig.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();

  private final JwtService jwt;
  private final UserRepository users;
  private final ProjectService projects;
  /** Lazily resolved (ObjectProvider) so this configurer never creates a
   * construction-time cycle with the broker's messaging template. */
  private final ObjectProvider<SimpMessagingTemplate> messaging;

  public WebSocketConfig(JwtService jwt, UserRepository users, ProjectService projects,
                         ObjectProvider<SimpMessagingTemplate> messaging) {
    this.jwt = jwt; this.users = users; this.projects = projects; this.messaging = messaging;
  }
  @Override
  public void registerStompEndpoints(StompEndpointRegistry registry) {
    registry.addEndpoint("/ws").setAllowedOriginPatterns("*");
    registry.addEndpoint("/ws").setAllowedOriginPatterns("*").withSockJS();
  }
  @Override
  public void configureMessageBroker(MessageBrokerRegistry registry) {
    registry.enableSimpleBroker("/topic", "/queue");
    registry.setApplicationDestinationPrefixes("/app");
    registry.setUserDestinationPrefix("/user");
  }
  @Override
  public void configureClientInboundChannel(ChannelRegistration registration) {
    registration.interceptors(new ChannelInterceptor() {
      @Override
      public Message<?> preSend(Message<?> message, MessageChannel channel) {
        StompHeaderAccessor accessor = MessageHeaderAccessor.getAccessor(message, StompHeaderAccessor.class);
        if (accessor == null) return message;
        if (StompCommand.CONNECT.equals(accessor.getCommand())) {
          String header = accessor.getFirstNativeHeader("Authorization");
          if (header == null) throw new IllegalArgumentException("Missing Authorization header on STOMP CONNECT");
          String token = header.trim();
          if (token.toLowerCase().startsWith("bearer ")) token = token.substring(7).trim();
          UUID userId;
          try { userId = jwt.parseUserId(token); }
          catch (Exception e) { throw new IllegalArgumentException("Invalid JWT on STOMP CONNECT"); }
          if (!users.existsById(userId)) throw new IllegalArgumentException("Unknown user on STOMP CONNECT");
          accessor.setUser(new UsernamePasswordAuthenticationToken(userId, null, List.of()));
          return message;
        }
        if (StompCommand.SUBSCRIBE.equals(accessor.getCommand())) {
          return authorizeSubscribe(accessor, message);
        }
        return message;
      }
    });
  }

  /**
   * Allows a SUBSCRIBE only when the destination is either a user queue
   * (e.g. {@code /user/queue/errors}) or a project topic the authenticated
   * user owns. A rejected project subscription is dropped and the client
   * is told why on {@code /user/queue/errors}; it is never registered, so
   * no events leak to a non-owner.
   */
  private Message<?> authorizeSubscribe(StompHeaderAccessor accessor, Message<?> message) {
    String destination = accessor.getDestination();
    if (destination == null || destination.startsWith("/user/")) return message;
    if (!destination.startsWith("/topic/projects/")) {
      rejectSubscribe(accessor, destination, "Unknown topic: " + destination);
      return null;
    }
    String[] parts = destination.split("/");
    // ["", "topic", "projects", "{projectId}", "{stream}"]
    if (parts.length < 5) {
      rejectSubscribe(accessor, destination, "Malformed topic: " + destination);
      return null;
    }
    UUID projectId;
    try { projectId = UUID.fromString(parts[3]); }
    catch (IllegalArgumentException e) {
      rejectSubscribe(accessor, destination, "Malformed project id in topic: " + destination);
      return null;
    }
    UUID userId = userIdOf(accessor);
    if (userId == null) {
      rejectSubscribe(accessor, destination, "Unauthenticated subscription to " + destination);
      return null;
    }
    try {
      projects.getOwned(projectId, userId);
    } catch (NoSuchElementException e) {
      rejectSubscribe(accessor, destination,
          "Project not found or not owned by the authenticated user: " + projectId);
      return null;
    }
    return message;
  }

  private UUID userIdOf(StompHeaderAccessor accessor) {
    if (accessor.getUser() == null) return null;
    try { return UUID.fromString(accessor.getUser().getName()); }
    catch (IllegalArgumentException e) { return null; }
  }

  /** Sends a JSON error to the subscriber's /user/queue/errors (best effort). */
  private void rejectSubscribe(StompHeaderAccessor accessor, String destination, String reason) {
    UUID userId = userIdOf(accessor);
    log.info("rejected STOMP SUBSCRIBE to {} for user {}: {}", destination, userId, reason);
    if (userId == null) return;
    try {
      SimpMessagingTemplate template = messaging.getIfAvailable();
      if (template == null) return;
      ObjectNode error = MAPPER.createObjectNode();
      error.put("code", "FORBIDDEN");
      error.put("message", reason);
      error.put("destination", destination);
      template.convertAndSendToUser(userId.toString(), "/queue/errors", error);
    } catch (Exception e) {
      log.warn("could not send subscription-rejection error to user {}: {}", userId, e.toString());
    }
  }
}

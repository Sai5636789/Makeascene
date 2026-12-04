package com.scenemind.realtime;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.data.redis.connection.RedisConnectionFactory;
import org.springframework.data.redis.listener.PatternTopic;
import org.springframework.data.redis.listener.RedisMessageListenerContainer;

/**
 * Subscribes the {@link SceneEventRedisBridge} to every per-project event
 * channel ({@code scenemind:events:*}). The container runs the listener on
 * its own thread, so Redis delivery never blocks a request thread.
 */
@Configuration
public class RedisEventConfig {

  @Bean
  public RedisMessageListenerContainer sceneEventListenerContainer(
      RedisConnectionFactory connectionFactory, SceneEventRedisBridge bridge) {
    RedisMessageListenerContainer container = new RedisMessageListenerContainer();
    container.setConnectionFactory(connectionFactory);
    container.addMessageListener(bridge, new PatternTopic(SceneEventRedisBridge.CHANNEL_PREFIX + "*"));
    return container;
  }
}

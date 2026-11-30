package com.scenemind.health;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class HealthEndpointTest {
  @Autowired MockMvc mvc;
  @Test
  void healthReportsPostgresAndRedisUpAndOllamaDown() throws Exception {
    mvc.perform(get("/api/v1/health"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.postgres").value("UP"))
        .andExpect(jsonPath("$.redis").value("UP"))
        .andExpect(jsonPath("$.ollama").value(org.hamcrest.Matchers.containsString("DOWN")));
  }
  @Test
  void actuatorHealthIsUp() throws Exception {
    mvc.perform(get("/actuator/health")).andExpect(status().isOk());
  }
}

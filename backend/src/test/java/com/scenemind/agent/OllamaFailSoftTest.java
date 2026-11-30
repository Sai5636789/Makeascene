package com.scenemind.agent;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class OllamaFailSoftTest {
  @Autowired MockMvc mvc;
  @Test
  void chatReturns503WhenOllamaUnreachable() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "agent@test.local");
    mvc.perform(post("/api/v1/agent/chat").header("Authorization", "Bearer " + token)
        .contentType("application/json").content("{\"prompt\":\"hello\"}"))
        .andExpect(status().isServiceUnavailable());
  }
}

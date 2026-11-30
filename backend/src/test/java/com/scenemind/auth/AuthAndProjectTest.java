package com.scenemind.auth;
import com.scenemind.TestAuthHelper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class AuthAndProjectTest {
  @Autowired MockMvc mvc;
  @Test
  void registerLoginAndCreateProject() throws Exception {
    String token = TestAuthHelper.registerAndLogin(mvc, "alice@test.local");
    mvc.perform(post("/api/v1/auth/login").contentType("application/json")
        .content("{\"email\":\"alice@test.local\",\"password\":\"Password123!\"}"))
        .andExpect(status().isOk()).andExpect(jsonPath("$.token").exists());
    String projectId = TestAuthHelper.createProject(mvc, token, "My Studio");
    mvc.perform(get("/api/v1/projects").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andExpect(jsonPath("$[0].id").value(projectId));
    mvc.perform(get("/api/v1/projects/" + projectId).header("Authorization", "Bearer " + token))
        .andExpect(status().isOk()).andExpect(jsonPath("$.name").value("My Studio"));
  }
  @Test
  void duplicateRegistrationIsConflict() throws Exception {
    TestAuthHelper.registerAndLogin(mvc, "dup@test.local");
    mvc.perform(post("/api/v1/auth/register").contentType("application/json")
        .content("{\"email\":\"dup@test.local\",\"password\":\"Password123!\"}"))
        .andExpect(status().isConflict());
  }
  @Test
  void unauthenticatedProjectListIsForbidden() throws Exception {
    mvc.perform(get("/api/v1/projects")).andExpect(status().isForbidden());
  }
  @Test
  void wrongPasswordIsUnauthorized() throws Exception {
    TestAuthHelper.registerAndLogin(mvc, "bob@test.local");
    mvc.perform(post("/api/v1/auth/login").contentType("application/json")
        .content("{\"email\":\"bob@test.local\",\"password\":\"WrongPass123!\"}"))
        .andExpect(status().isUnauthorized());
  }
  @Test
  void otherUserCannotSeeProject() throws Exception {
    String tokenA = TestAuthHelper.registerAndLogin(mvc, "owner@test.local");
    String projectId = TestAuthHelper.createProject(mvc, tokenA, "Private");
    String tokenB = TestAuthHelper.registerAndLogin(mvc, "other@test.local");
    mvc.perform(get("/api/v1/projects/" + projectId).header("Authorization", "Bearer " + tokenB))
        .andExpect(status().isNotFound());
  }
}

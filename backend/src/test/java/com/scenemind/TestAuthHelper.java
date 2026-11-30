package com.scenemind;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
public class TestAuthHelper {
  private static final ObjectMapper M = new ObjectMapper();
  public static String registerAndLogin(MockMvc mvc, String email) throws Exception {
    MvcResult r = mvc.perform(post("/api/v1/auth/register")
        .contentType("application/json")
        .content("{\"email\":\"" + email + "\",\"password\":\"Password123!\",\"displayName\":\"Test\"}"))
        .andExpect(status().isCreated()).andReturn();
    return M.readTree(r.getResponse().getContentAsString()).path("token").asText();
  }
  public static String createProject(MockMvc mvc, String token, String name) throws Exception {
    MvcResult r = mvc.perform(post("/api/v1/projects")
        .header("Authorization", "Bearer " + token)
        .contentType("application/json")
        .content("{\"name\":\"" + name + "\"}"))
        .andExpect(status().isCreated()).andReturn();
    return M.readTree(r.getResponse().getContentAsString()).path("id").asText();
  }
  public static JsonNode read(String json) throws Exception { return M.readTree(json); }
}

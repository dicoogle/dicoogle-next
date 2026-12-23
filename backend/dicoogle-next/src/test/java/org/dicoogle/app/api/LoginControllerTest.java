package org.dicoogle.app.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.Optional;
import java.util.Set;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.BearerTokenAuthenticator;
import org.dicoogle.sdk.auth.LoginMethod;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(LoginControllerTest.ExternalBackendConfig.class)
class LoginControllerTest {

  @Autowired private MockMvc mockMvc;

  @Test
  void loginIssuesSessionTokenForLocalUser() throws Exception {
    String body =
        mockMvc
            .perform(post("/login").param("username", "dicoogle").param("password", "dicoogle"))
            .andExpect(status().isOk())
            .andExpect(jsonPath("$.user").value("dicoogle"))
            .andExpect(jsonPath("$.admin").value(true))
            .andReturn()
            .getResponse()
            .getContentAsString();
    String token = new ObjectMapper().readTree(body).get("token").asText();

    mockMvc
        .perform(get("/login").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user").value("dicoogle"))
        .andExpect(jsonPath("$.admin").value(true));
    mockMvc
        .perform(get("/system/status").header("Authorization", token))
        .andExpect(status().isOk());
  }

  @Test
  void logoutEndsTheSession() throws Exception {
    String body =
        mockMvc
            .perform(post("/login").param("username", "dicoogle").param("password", "dicoogle"))
            .andExpect(status().isOk())
            .andReturn()
            .getResponse()
            .getContentAsString();
    String token = new ObjectMapper().readTree(body).get("token").asText();

    mockMvc
        .perform(post("/logout").header("Authorization", "Bearer " + token))
        .andExpect(status().isOk());
    mockMvc
        .perform(get("/system/status").header("Authorization", "Bearer " + token))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void wrongPasswordIsRejected() throws Exception {
    mockMvc
        .perform(post("/login").param("username", "dicoogle").param("password", "nope"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void externalBearerTokenIsAcceptedByItsBackend() throws Exception {
    mockMvc
        .perform(get("/login").header("Authorization", "Bearer ext-token"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$.user").value("carol"))
        .andExpect(jsonPath("$.admin").value(false));
    mockMvc
        .perform(get("/user").header("Authorization", "Bearer ext-token"))
        .andExpect(status().isForbidden());
    mockMvc
        .perform(get("/system/status").header("Authorization", "Bearer bad-token"))
        .andExpect(status().isUnauthorized());
  }

  @Test
  void loginMethodsArePublic() throws Exception {
    mockMvc
        .perform(get("/auth/methods"))
        .andExpect(status().isOk())
        .andExpect(jsonPath("$[0].backendId").value("local"))
        .andExpect(jsonPath("$[0].type").value("PASSWORD"))
        .andExpect(jsonPath("$[1].backendId").value("ext"))
        .andExpect(jsonPath("$[1].type").value("NONE"));
  }

  @TestConfiguration
  static class ExternalBackendConfig {

    @Bean
    AuthenticationBackend externalBackend() {
      return new ExternalBackend();
    }
  }

  static class ExternalBackend implements AuthenticationBackend, BearerTokenAuthenticator {

    @Override
    public PluginMetadata metadata() {
      return new PluginMetadata("ext", "External", "1", PLUGIN_TYPE);
    }

    @Override
    public LoginMethod loginMethod() {
      return new LoginMethod("ext", LoginMethod.Type.NONE, "External", null);
    }

    @Override
    public Optional<AuthenticatedUser> authenticateToken(String token) {
      return "ext-token".equals(token)
          ? Optional.of(AuthenticatedUser.of("carol", "ext", Set.of("user")))
          : Optional.empty();
    }
  }
}

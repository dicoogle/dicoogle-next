package org.dicoogle.app.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.BearerTokenAuthenticator;
import org.dicoogle.sdk.auth.LoginMethod;
import org.hamcrest.BaseMatcher;
import org.hamcrest.Description;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Test suite for logging in to Dicoogle */
// The extra backend gives this class its own Spring context, so it needs its own index: the Lucene
// write lock of the shared one may be held by the cached context of the other tests.
@SpringBootTest(properties = "app.query.lucene.index-name=dicoogle-lucene-login")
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

  @Test
  void logInWithDefaultCredentialsSucceeds() throws Exception {
    mockMvc
        .perform(post("/login").param("username", "dicoogle").param("password", "dicoogle"))
        .andExpect(status().isOk());
  }

  @Test
  void preflightForProtectedPostSucceeds() throws Exception {
    mockMvc
        .perform(
            options("/login")
                .header("Origin", "http://localhost:5173")
                .header("Access-Control-Request-Method", "POST")
                .header("Access-Control-Request-Headers", "authorization,content-type"))
        .andExpect(status().isOk())
        .andExpect(header().string("Access-Control-Allow-Origin", "http://localhost:5173"))
        .andExpect(header().exists("Access-Control-Allow-Methods"))
        .andExpect(header().string("Access-Control-Allow-Methods", containsString("POST")));
  }

  /**
   * Custom matcher: if the thing to match is a single string, look for the value in it. Otherwise,
   * look for it in the list.
   */
  private static final <T> BaseMatcher<T> containsString(String value) {
    return new BaseMatcher<T>() {
      @Override
      public boolean matches(Object actual) {
        return switch (actual) {
          case String str -> str.contains(value);
          case List<?> list -> list.contains(value);
          default -> false;
        };
      }

      @Override
      public void describeTo(Description description) {
        description.appendText("should contain ").appendText(value);
      }
    };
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

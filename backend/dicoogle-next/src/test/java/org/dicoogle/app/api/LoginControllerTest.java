package org.dicoogle.app.api;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.options;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import org.hamcrest.BaseMatcher;
import org.hamcrest.Description;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

/** Test suite for logging in to Dicoogle */
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class LoginControllerTest {

  @Autowired private MockMvc mockMvc;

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

  /** Custom matcher: if the thing to match is a single string, find the value. Otherwise */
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
}

package org.dicoogle.app.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;

import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.dicoogle.sdk.auth.LoginMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockFilterChain;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;

class TokenAuthenticationFilterTest {

  private final AtomicReference<Supplier<Optional<AuthenticatedUser>>> refresh =
      new AtomicReference<>();
  private final TokenService tokens = new TokenService(Duration.ofHours(1));
  private final TokenAuthenticationFilter filter =
      new TokenAuthenticationFilter(
          tokens, new AuthenticationService(List.of(new Backend()), List.of()), false);

  @AfterEach
  void clear() {
    SecurityContextHolder.clearContext();
  }

  @Test
  void keepsSessionWhenBackendFailsTemporarily() throws Exception {
    String token = tokens.createToken(AuthenticatedUser.of("alice", "b", Set.of()));

    refresh.set(
        () -> {
          throw new AuthenticationBackendException("provider down");
        });
    run(token);
    assertNull(SecurityContextHolder.getContext().getAuthentication());
    assertNotNull(tokens.validateToken(token), "session kept");

    refresh.set(() -> Optional.of(AuthenticatedUser.of("alice", "b", Set.of())));
    run(token);
    assertEquals("alice", SecurityContextHolder.getContext().getAuthentication().getName());
  }

  @Test
  void revokesSessionWhenUserIsGone() throws Exception {
    String token = tokens.createToken(AuthenticatedUser.of("alice", "b", Set.of()));

    refresh.set(Optional::empty);
    run(token);

    assertNull(SecurityContextHolder.getContext().getAuthentication());
    assertNull(tokens.validateToken(token), "session revoked");
  }

  private void run(String token) throws Exception {
    SecurityContextHolder.clearContext();
    var request = new MockHttpServletRequest();
    request.addHeader("Authorization", "Bearer " + token);
    filter.doFilter(request, new MockHttpServletResponse(), new MockFilterChain());
  }

  private class Backend implements AuthenticationBackend {

    @Override
    public PluginMetadata metadata() {
      return new PluginMetadata("b", "b", "1", PLUGIN_TYPE);
    }

    @Override
    public LoginMethod loginMethod() {
      return LoginMethod.password("b", "b");
    }

    @Override
    public Optional<AuthenticatedUser> refresh(AuthenticatedUser cached) {
      return refresh.get().get();
    }
  }
}

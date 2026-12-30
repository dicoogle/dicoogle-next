package org.dicoogle.app.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.dicoogle.sdk.auth.BearerTokenAuthenticator;
import org.dicoogle.sdk.auth.LoginMethod;
import org.dicoogle.sdk.auth.PasswordAuthenticator;
import org.junit.jupiter.api.Test;

class AuthenticationServiceTest {

  @Test
  void triesPasswordBackendsInConfiguredOrder() {
    var a = new FakeBackend("a", "alice", "pw");
    var b = new FakeBackend("b", "alice", "other");
    var service = new AuthenticationService(List.of(a, b), List.of("b", "a"));

    assertEquals("b", service.authenticatePassword("alice", "other").orElseThrow().backendId());
    assertEquals("a", service.authenticatePassword("alice", "pw").orElseThrow().backendId());
    assertTrue(service.authenticatePassword("alice", "wrong").isEmpty());
  }

  @Test
  void skipsFailingBackends() {
    var broken =
        new FakeBackend("broken", "alice", "pw") {
          @Override
          public Optional<AuthenticatedUser> authenticate(String username, String password) {
            throw new AuthenticationBackendException("unreachable");
          }
        };
    var ok = new FakeBackend("ok", "alice", "pw");
    var service = new AuthenticationService(List.of(broken, ok), List.of());

    assertEquals("ok", service.authenticatePassword("alice", "pw").orElseThrow().backendId());
  }

  @Test
  void onlyConfiguredBackendsAreUsed() {
    var a = new FakeBackend("a", "alice", "pw");
    var b = new FakeBackend("b", "bob", "pw");
    var service = new AuthenticationService(List.of(a, b), List.of("b"));

    assertTrue(service.authenticatePassword("alice", "pw").isEmpty());
    assertEquals(
        List.of("b"), service.loginMethods().stream().map(LoginMethod::backendId).toList());
  }

  @Test
  void localComesFirstByDefault() {
    var ext = new FakeBackend("ext", "alice", "pw");
    var local = new FakeBackend("local", "alice", "pw");
    var service = new AuthenticationService(List.of(ext, local), List.of());

    assertEquals("local", service.backends().get(0).metadata().id());
  }

  @Test
  void bearerTokensGoToTokenBackends() {
    var a = new FakeBackend("a", "alice", "pw");
    var service = new AuthenticationService(List.of(a), List.of());

    assertEquals("alice", service.authenticateBearer("token-alice").orElseThrow().username());
    assertTrue(service.authenticateBearer("nope").isEmpty());
  }

  @Test
  void refreshUsesTheBackendThatAuthenticatedTheUser() {
    var a = new FakeBackend("a", "alice", "pw");
    var service = new AuthenticationService(List.of(a), List.of());

    assertTrue(service.refresh(AuthenticatedUser.of("alice", "a", Set.of())).isPresent());
    assertTrue(service.refresh(AuthenticatedUser.of("alice", "gone", Set.of())).isEmpty());
  }

  @Test
  void refreshFailureIsReportedNotTreatedAsUserGone() {
    var flaky =
        new FakeBackend("a", "alice", "pw") {
          @Override
          public Optional<AuthenticatedUser> refresh(AuthenticatedUser cached) {
            throw new IllegalStateException("provider down");
          }
        };
    var service = new AuthenticationService(List.of(flaky), List.of());

    assertThrows(
        AuthenticationBackendException.class,
        () -> service.refresh(AuthenticatedUser.of("alice", "a", Set.of())));
  }

  @Test
  void logoutGoesToTheIssuingBackendAndNeverThrows() {
    var calls = new java.util.ArrayList<String>();
    var a =
        new FakeBackend("a", "alice", "pw") {
          @Override
          public void logout(AuthenticatedUser user) {
            calls.add(user.username());
            throw new IllegalStateException("provider down");
          }
        };
    var service = new AuthenticationService(List.of(a), List.of());

    service.logout(AuthenticatedUser.of("alice", "a", Set.of()));
    service.logout(AuthenticatedUser.of("bob", "gone", Set.of()));

    assertEquals(List.of("alice"), calls);
  }

  @Test
  void rejectsUnknownAndDuplicateIds() {
    var a = new FakeBackend("a", "alice", "pw");
    assertThrows(
        IllegalStateException.class, () -> new AuthenticationService(List.of(a), List.of("x")));
    assertThrows(
        IllegalStateException.class,
        () -> new AuthenticationService(List.of(a, new FakeBackend("a", "b", "c")), List.of()));
    assertThrows(IllegalStateException.class, () -> new AuthenticationService(List.of(), null));
  }

  static class FakeBackend
      implements AuthenticationBackend, PasswordAuthenticator, BearerTokenAuthenticator {

    private final String id;
    private final String username;
    private final String password;

    FakeBackend(String id, String username, String password) {
      this.id = id;
      this.username = username;
      this.password = password;
    }

    @Override
    public PluginMetadata metadata() {
      return new PluginMetadata(id, id, "1", PLUGIN_TYPE);
    }

    @Override
    public LoginMethod loginMethod() {
      return LoginMethod.password(id, id);
    }

    @Override
    public Optional<AuthenticatedUser> authenticate(String user, String pass) {
      return username.equals(user) && password.equals(pass)
          ? Optional.of(AuthenticatedUser.of(user, id, Set.of()))
          : Optional.empty();
    }

    @Override
    public Optional<AuthenticatedUser> authenticateToken(String token) {
      return ("token-" + username).equals(token)
          ? Optional.of(AuthenticatedUser.of(username, id, Set.of()))
          : Optional.empty();
    }
  }
}

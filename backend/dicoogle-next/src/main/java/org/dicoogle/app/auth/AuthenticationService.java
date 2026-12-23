package org.dicoogle.app.auth;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.Function;
import java.util.stream.Collectors;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.dicoogle.sdk.auth.BearerTokenAuthenticator;
import org.dicoogle.sdk.auth.LoginMethod;
import org.dicoogle.sdk.auth.PasswordAuthenticator;
import org.dicoogle.sdk.auth.UserDirectory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** Routes authentication requests to the configured {@link AuthenticationBackend}s, in order. */
public class AuthenticationService {

  private static final Logger log = LoggerFactory.getLogger(AuthenticationService.class);

  private final List<AuthenticationBackend> backends;
  private final Map<String, AuthenticationBackend> byId;

  public AuthenticationService(List<AuthenticationBackend> available, List<String> order) {
    Map<String, AuthenticationBackend> ids = new java.util.LinkedHashMap<>();
    for (AuthenticationBackend backend : available) {
      String id = backend.metadata().id();
      if (ids.putIfAbsent(id, backend) != null) {
        throw new IllegalStateException("Duplicate authentication backend id: " + id);
      }
    }
    List<AuthenticationBackend> selected = new ArrayList<>();
    if (order == null || order.isEmpty()) {
      selected.addAll(ids.values());
      selected.sort(Comparator.comparing(b -> !LocalAuthIds.LOCAL.equals(b.metadata().id())));
    } else {
      for (String id : order) {
        AuthenticationBackend backend = ids.get(id);
        if (backend == null) {
          throw new IllegalStateException(
              "Unknown authentication backend '%s' in app.auth.backends (available: %s)"
                  .formatted(id, ids.keySet()));
        }
        selected.add(backend);
      }
    }
    if (selected.isEmpty()) {
      throw new IllegalStateException("No authentication backend is enabled");
    }
    this.backends = List.copyOf(selected);
    this.byId =
        backends.stream()
            .collect(Collectors.toUnmodifiableMap(b -> b.metadata().id(), Function.identity()));
    log.info("Authentication backends: {}", backends.stream().map(b -> b.metadata().id()).toList());
  }

  public List<AuthenticationBackend> backends() {
    return backends;
  }

  public Optional<AuthenticatedUser> authenticatePassword(String username, String password) {
    return firstMatch(
        PasswordAuthenticator.class, (backend, auth) -> auth.authenticate(username, password));
  }

  public Optional<AuthenticatedUser> authenticateBearer(String token) {
    return firstMatch(
        BearerTokenAuthenticator.class, (backend, auth) -> auth.authenticateToken(token));
  }

  /**
   * Re-validates a user from a Dicoogle session.
   *
   * @return the current user, or empty if the session must end (backend no longer configured, user
   *     gone or disabled)
   * @throws AuthenticationBackendException if the backend cannot decide right now; the session
   *     should be kept
   */
  public Optional<AuthenticatedUser> refresh(AuthenticatedUser user) {
    AuthenticationBackend backend = byId.get(user.backendId());
    if (backend == null) {
      return Optional.empty();
    }
    try {
      Optional<AuthenticatedUser> current = backend.refresh(user);
      return current == null ? Optional.empty() : current;
    } catch (AuthenticationBackendException ex) {
      log.warn(
          "Authentication backend '{}' failed to refresh a user: {}",
          user.backendId(),
          ex.getMessage());
      throw ex;
    } catch (RuntimeException ex) {
      log.warn("Authentication backend '{}' failed to refresh a user", user.backendId(), ex);
      throw new AuthenticationBackendException("Failed to refresh user", ex);
    }
  }

  /** Tells the backend that authenticated the user that their session ended. Never throws. */
  public void logout(AuthenticatedUser user) {
    AuthenticationBackend backend = byId.get(user.backendId());
    if (backend == null) {
      return;
    }
    try {
      backend.logout(user);
    } catch (RuntimeException ex) {
      log.warn("Authentication backend '{}' failed to log a user out", user.backendId(), ex);
    }
  }

  public List<LoginMethod> loginMethods() {
    return backends.stream().map(AuthenticationBackend::loginMethod).toList();
  }

  /** The first backend whose users can be managed through the API, if any. */
  public Optional<UserDirectory> userDirectory() {
    return backends.stream()
        .filter(UserDirectory.class::isInstance)
        .map(UserDirectory.class::cast)
        .findFirst();
  }

  private <C> Optional<AuthenticatedUser> firstMatch(
      Class<C> capability,
      java.util.function.BiFunction<AuthenticationBackend, C, Optional<AuthenticatedUser>> call) {
    for (AuthenticationBackend backend : backends) {
      if (!capability.isInstance(backend)) {
        continue;
      }
      try {
        Optional<AuthenticatedUser> user = call.apply(backend, capability.cast(backend));
        if (user != null && user.isPresent()) {
          return user;
        }
      } catch (AuthenticationBackendException ex) {
        log.warn(
            "Authentication backend '{}' failed: {}", backend.metadata().id(), ex.getMessage());
      } catch (RuntimeException ex) {
        log.warn("Authentication backend '{}' failed", backend.metadata().id(), ex);
      }
    }
    return Optional.empty();
  }
}

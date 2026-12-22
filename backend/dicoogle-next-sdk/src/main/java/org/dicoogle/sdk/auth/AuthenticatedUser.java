package org.dicoogle.sdk.auth;

import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * An identity established by an {@link AuthenticationBackend}.
 *
 * <p>Roles are backend-neutral, lower-case names. The framework grants administrative access to
 * users holding {@link #ADMIN_ROLE}; backends map their own role or group names onto it (for
 * example, a Keycloak realm role {@code dicoogle-admin} becomes {@code admin}).
 *
 * @param username the unique user name within the backend; never blank
 * @param backendId the {@link org.dicoogle.sdk.PluginMetadata#id() id} of the backend that
 *     authenticated the user
 * @param displayName a human-readable name; falls back to {@code username}
 * @param roles the user's roles; never {@code null}
 * @param attributes extra backend-specific information (e.g. e-mail, token claims); never {@code
 *     null}
 */
public record AuthenticatedUser(
    String username,
    String backendId,
    String displayName,
    Set<String> roles,
    Map<String, Object> attributes) {

  /** The role that grants administrative access. */
  public static final String ADMIN_ROLE = "admin";

  /** The role every authenticated user holds when the backend assigns none. */
  public static final String USER_ROLE = "user";

  public AuthenticatedUser {
    if (username == null || username.isBlank()) {
      throw new IllegalArgumentException("username must not be blank");
    }
    Objects.requireNonNull(backendId, "backendId");
    displayName = displayName == null || displayName.isBlank() ? username : displayName;
    roles = roles == null || roles.isEmpty() ? Set.of(USER_ROLE) : Set.copyOf(roles);
    attributes = attributes == null ? Map.of() : Map.copyOf(attributes);
  }

  /**
   * Creates a user with no display name or attributes.
   *
   * @param username the user name
   * @param backendId the authenticating backend's id
   * @param roles the user's roles
   * @return the user
   */
  public static AuthenticatedUser of(String username, String backendId, Set<String> roles) {
    return new AuthenticatedUser(username, backendId, null, roles, null);
  }

  /**
   * Returns whether the user holds {@link #ADMIN_ROLE}.
   *
   * @return {@code true} for administrators
   */
  public boolean isAdmin() {
    return roles.contains(ADMIN_ROLE);
  }
}

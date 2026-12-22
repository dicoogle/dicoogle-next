package org.dicoogle.sdk.auth;

import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * How a user signs in with an {@link AuthenticationBackend}. Exposed to clients by {@code GET
 * /auth/methods}.
 *
 * @param backendId the backend's id
 * @param type the kind of login
 * @param label a human-readable label for a login button (e.g. {@code "Sign in with Keycloak"})
 * @param properties type-specific settings for the client, such as the OpenID Connect issuer and
 *     client id for {@link Type#OIDC}; must contain no secrets
 */
public record LoginMethod(
    String backendId, Type type, String label, Map<String, Object> properties) {

  /** The kinds of login a client may have to offer. */
  public enum Type {
    /** A user name and password form, sent to {@code POST /login}. */
    PASSWORD,
    /**
     * An OpenID Connect authorization code flow with PKCE, run by the client against the provider.
     * The client then sends the access token as a bearer token. Properties: {@code issuer}, {@code
     * clientId}, {@code scopes}.
     */
    OIDC,
    /** No interactive login; the backend only accepts tokens obtained elsewhere. */
    NONE
  }

  public LoginMethod {
    Objects.requireNonNull(backendId, "backendId");
    Objects.requireNonNull(type, "type");
    label = label == null ? backendId : label;
    properties = properties == null ? Map.of() : Map.copyOf(properties);
  }

  /**
   * A password login.
   *
   * @param backendId the backend's id
   * @param label the label
   * @return the login method
   */
  public static LoginMethod password(String backendId, String label) {
    return new LoginMethod(backendId, Type.PASSWORD, label, Map.of());
  }

  /**
   * An OpenID Connect login.
   *
   * @param backendId the backend's id
   * @param label the label
   * @param issuer the issuer URI
   * @param clientId the public client id the client should use
   * @param scopes the scopes to request
   * @return the login method
   */
  public static LoginMethod oidc(
      String backendId, String label, String issuer, String clientId, List<String> scopes) {
    return new LoginMethod(
        backendId,
        Type.OIDC,
        label,
        Map.of("issuer", issuer, "clientId", clientId, "scopes", List.copyOf(scopes)));
  }
}

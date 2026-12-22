package org.dicoogle.sdk.auth;

import java.util.Optional;
import org.dicoogle.sdk.DicooglePlugin;

/**
 * A source of user identities, such as the built-in user file, LDAP or an OpenID Connect provider
 * like Keycloak.
 *
 * <p>A backend declares what it can do by also implementing one or more capability interfaces:
 *
 * <ul>
 *   <li>{@link PasswordAuthenticator}: checks a user name and password. Used by {@code POST /login}
 *       and by HTTP Basic authentication.
 *   <li>{@link BearerTokenAuthenticator}: accepts tokens issued by an external party (e.g. a JWT
 *       access token issued by Keycloak), sent as {@code Authorization: Bearer ...}.
 *   <li>{@link UserDirectory}: lets administrators list, create and delete users through the
 *       Dicoogle API.
 * </ul>
 *
 * <p>Backends are consulted in the order given by {@code app.auth.backends}; the first one that
 * recognises the credentials wins. A backend that does not recognise them returns {@link
 * Optional#empty()} so the next one is tried.
 *
 * <p>The {@link org.dicoogle.sdk.PluginMetadata#type() metadata type} of a backend should be {@link
 * #PLUGIN_TYPE}.
 */
public interface AuthenticationBackend extends DicooglePlugin {

  /** The plugin type token for authentication backends. */
  String PLUGIN_TYPE = "auth";

  /**
   * Describes how a user signs in with this backend, so that clients such as the web app can show
   * the right login screen.
   *
   * @return the login method; never {@code null}
   */
  LoginMethod loginMethod();

  /**
   * Looks a user up again by name.
   *
   * <p>Dicoogle calls this on every request carrying a session token it issued, so that disabling
   * or deleting a user, or changing their roles, takes effect immediately. Backends that cannot
   * look users up (for example, a token-only backend) return the {@code cached} user unchanged,
   * which is the default.
   *
   * @param cached the user as authenticated when the session was created
   * @return the current user, or empty if the user no longer exists or is disabled
   */
  default Optional<AuthenticatedUser> refresh(AuthenticatedUser cached) {
    return Optional.of(cached);
  }
}

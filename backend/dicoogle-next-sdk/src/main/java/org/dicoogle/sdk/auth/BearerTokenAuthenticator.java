package org.dicoogle.sdk.auth;

import java.util.Optional;

/**
 * Capability of an {@link AuthenticationBackend} that accepts externally issued bearer tokens, such
 * as OAuth 2.0 / OpenID Connect access tokens.
 *
 * <p>Session tokens issued by Dicoogle itself are handled by the framework and never reach this
 * method.
 */
public interface BearerTokenAuthenticator {

  /**
   * Validates a bearer token.
   *
   * <p>Implementations should cheaply reject tokens that are not theirs (wrong format or issuer) by
   * returning empty, since every backend is tried in turn.
   *
   * @param token the raw token, without the {@code Bearer } prefix; never blank
   * @return the user the token was issued to, or empty if the token is not recognised, expired or
   *     invalid
   * @throws AuthenticationBackendException if the backend cannot be reached or fails
   */
  Optional<AuthenticatedUser> authenticateToken(String token);
}

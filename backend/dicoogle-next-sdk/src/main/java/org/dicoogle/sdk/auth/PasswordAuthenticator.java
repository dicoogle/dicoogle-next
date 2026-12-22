package org.dicoogle.sdk.auth;

import java.util.Optional;

/** Capability of an {@link AuthenticationBackend} that checks a user name and password. */
public interface PasswordAuthenticator {

  /**
   * Authenticates a user name and password.
   *
   * @param username the user name as typed; never {@code null}
   * @param password the password; never {@code null}
   * @return the user if the credentials are valid, or empty if this backend does not know the user
   *     or the password is wrong
   * @throws AuthenticationBackendException if the backend cannot be reached or fails
   */
  Optional<AuthenticatedUser> authenticate(String username, String password);
}

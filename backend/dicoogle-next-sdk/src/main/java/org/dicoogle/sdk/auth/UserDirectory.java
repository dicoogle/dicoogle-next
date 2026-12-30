package org.dicoogle.sdk.auth;

import java.util.List;

/**
 * Capability of an {@link AuthenticationBackend} whose users can be managed through the Dicoogle
 * API.
 *
 * <p>Backends whose users live in an external system (LDAP, Keycloak) usually do not implement
 * this; users are then managed in that system.
 */
public interface UserDirectory {

  /**
   * Lists the users of this backend.
   *
   * @return the users; never {@code null}
   */
  List<AuthenticatedUser> listUsers();

  /**
   * Creates a user.
   *
   * @param username the user name
   * @param password the initial password
   * @param admin whether the user is an administrator
   * @return the new user
   * @throws IllegalArgumentException if the user exists or the input is invalid
   */
  AuthenticatedUser createUser(String username, String password, boolean admin);

  /**
   * Deletes a user.
   *
   * @param username the user name
   * @throws IllegalArgumentException if the user does not exist
   */
  void deleteUser(String username);
}

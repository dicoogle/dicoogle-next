package org.dicoogle.app.auth;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import org.dicoogle.app.users.UserService;
import org.dicoogle.app.users.UserSettings;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.LoginMethod;
import org.dicoogle.sdk.auth.PasswordAuthenticator;
import org.dicoogle.sdk.auth.UserDirectory;

/** The built-in backend: users kept in a YAML file ({@code app.users.path}). */
public class LocalAuthenticationBackend
    implements AuthenticationBackend, PasswordAuthenticator, UserDirectory {

  private static final PluginMetadata METADATA =
      new PluginMetadata(LocalAuthIds.LOCAL, "Local users", "0.1.0", PLUGIN_TYPE);

  private final UserService userService;

  public LocalAuthenticationBackend(UserService userService) {
    this.userService = userService;
  }

  @Override
  public PluginMetadata metadata() {
    return METADATA;
  }

  @Override
  public LoginMethod loginMethod() {
    return LoginMethod.password(LocalAuthIds.LOCAL, "Sign in");
  }

  @Override
  public Optional<AuthenticatedUser> authenticate(String username, String password) {
    if (!userService.authenticate(username, password)) {
      return Optional.empty();
    }
    return Optional.ofNullable(userService.findByUsername(username)).map(this::toUser);
  }

  @Override
  public Optional<AuthenticatedUser> refresh(AuthenticatedUser cached) {
    UserSettings settings = userService.findByUsername(cached.username());
    if (settings == null || !settings.isEnabled()) {
      return Optional.empty();
    }
    return Optional.of(toUser(settings));
  }

  @Override
  public List<AuthenticatedUser> listUsers() {
    return userService.listUsers().stream().map(this::toUser).toList();
  }

  @Override
  public AuthenticatedUser createUser(String username, String password, boolean admin) {
    return toUser(userService.createUser(username, password, admin));
  }

  @Override
  public void deleteUser(String username) {
    userService.deleteUser(username);
  }

  private AuthenticatedUser toUser(UserSettings settings) {
    Set<String> roles = new LinkedHashSet<>(settings.getRoles());
    if (settings.isAdmin()) {
      roles.add(AuthenticatedUser.ADMIN_ROLE);
    } else {
      roles.remove(AuthenticatedUser.ADMIN_ROLE);
    }
    return AuthenticatedUser.of(settings.getUsername(), LocalAuthIds.LOCAL, roles);
  }
}

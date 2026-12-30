package org.dicoogle.app.auth;

import java.util.List;
import java.util.Locale;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;

/** A Spring Security authentication for an {@link AuthenticatedUser}. */
public class DicoogleAuthenticationToken extends AbstractAuthenticationToken {

  private final AuthenticatedUser user;

  public DicoogleAuthenticationToken(AuthenticatedUser user) {
    super(authorities(user));
    this.user = user;
    setAuthenticated(true);
  }

  private static List<GrantedAuthority> authorities(AuthenticatedUser user) {
    return user.roles().stream()
        .map(
            role ->
                (GrantedAuthority)
                    new SimpleGrantedAuthority("ROLE_" + role.toUpperCase(Locale.ROOT)))
        .toList();
  }

  @Override
  public Object getCredentials() {
    return null;
  }

  @Override
  public AuthenticatedUser getPrincipal() {
    return user;
  }

  @Override
  public String getName() {
    return user.username();
  }
}

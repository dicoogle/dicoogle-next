package org.dicoogle.app.auth;

import java.time.Instant;
import org.dicoogle.sdk.auth.AuthenticatedUser;

public class TokenEntry {

  private final String token;
  private final AuthenticatedUser user;
  private final Instant createdAt;
  private volatile Instant lastUsedAt;

  public TokenEntry(String token, AuthenticatedUser user) {
    this.token = token;
    this.user = user;
    this.createdAt = Instant.now();
    this.lastUsedAt = this.createdAt;
  }

  public String getToken() {
    return token;
  }

  public AuthenticatedUser getUser() {
    return user;
  }

  public String getUsername() {
    return user.username();
  }

  public Instant getCreatedAt() {
    return createdAt;
  }

  public Instant getLastUsedAt() {
    return lastUsedAt;
  }

  public void touch() {
    this.lastUsedAt = Instant.now();
  }
}

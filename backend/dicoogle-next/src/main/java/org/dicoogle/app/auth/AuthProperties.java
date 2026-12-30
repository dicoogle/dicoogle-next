package org.dicoogle.app.auth;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "app.auth")
public class AuthProperties {

  /**
   * Ids of the authentication backends to use, in the order they are tried. Empty means every
   * backend present, built-in {@code local} first.
   */
  private List<String> backends = new ArrayList<>();

  /** How long a session token issued by {@code POST /login} stays valid. */
  private Duration tokenTtl = Duration.ofHours(1);

  private final Local local = new Local();

  public List<String> getBackends() {
    return backends;
  }

  public void setBackends(List<String> backends) {
    this.backends = backends == null ? new ArrayList<>() : new ArrayList<>(backends);
  }

  public Duration getTokenTtl() {
    return tokenTtl;
  }

  public void setTokenTtl(Duration tokenTtl) {
    this.tokenTtl = tokenTtl;
  }

  public Local getLocal() {
    return local;
  }

  public static class Local {

    /** Whether the built-in user file backend is enabled. */
    private boolean enabled = true;

    public boolean isEnabled() {
      return enabled;
    }

    public void setEnabled(boolean enabled) {
      this.enabled = enabled;
    }
  }
}

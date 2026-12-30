package org.dicoogle.auth.oidc;

import java.util.ArrayList;
import java.util.List;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Settings of the OpenID Connect backend ({@code app.auth.oidc}). Defaults suit Keycloak. */
@ConfigurationProperties(prefix = "app.auth.oidc")
public class OidcAuthProperties {

  /** Whether the backend is enabled. */
  private boolean enabled;

  /** The backend id, used in {@code app.auth.backends}. */
  private String id = "oidc";

  /** Label of the login button. */
  private String label = "Sign in with single sign-on";

  /** The issuer URI, e.g. {@code https://sso.example.org/realms/dicoogle} for Keycloak. */
  private String issuerUri;

  /** The client id of Dicoogle at the provider. */
  private String clientId;

  /** The client secret, only needed for the password grant with a confidential client. */
  private String clientSecret;

  /**
   * Accepted token audiences. When set, a token is accepted only if its {@code aud} contains one of
   * them. When empty, a token is accepted if its {@code aud} contains {@link #clientId} or its
   * {@code azp} equals it.
   */
  private List<String> audiences = new ArrayList<>();

  /** Scopes the web app should request. */
  private List<String> scopes = new ArrayList<>(List.of("openid", "profile"));

  /** The claim holding the user name. */
  private String usernameClaim = "preferred_username";

  /**
   * Claims holding role names, as dot-separated paths. {@code {clientId}} is replaced by {@link
   * #clientId}. The defaults read Keycloak realm and client roles.
   */
  private List<String> roleClaims =
      new ArrayList<>(List.of("realm_access.roles", "resource_access.{clientId}.roles"));

  /** Provider roles that grant Dicoogle administrative access. */
  private List<String> adminRoles = new ArrayList<>(List.of("dicoogle-admin"));

  /** If not empty, only users holding one of these provider roles may sign in. */
  private List<String> requiredRoles = new ArrayList<>();

  /**
   * Whether {@code POST /login} with a user name and password is forwarded to the provider (OAuth
   * 2.0 resource owner password grant; "Direct access grants" in Keycloak). Lets the built-in login
   * form and existing Dicoogle clients work unchanged.
   */
  private boolean passwordGrantEnabled;

  public boolean isEnabled() {
    return enabled;
  }

  public void setEnabled(boolean enabled) {
    this.enabled = enabled;
  }

  public String getId() {
    return id;
  }

  public void setId(String id) {
    this.id = id;
  }

  public String getLabel() {
    return label;
  }

  public void setLabel(String label) {
    this.label = label;
  }

  public String getIssuerUri() {
    return issuerUri;
  }

  public void setIssuerUri(String issuerUri) {
    this.issuerUri = issuerUri;
  }

  public String getClientId() {
    return clientId;
  }

  public void setClientId(String clientId) {
    this.clientId = clientId;
  }

  public String getClientSecret() {
    return clientSecret;
  }

  public void setClientSecret(String clientSecret) {
    this.clientSecret = clientSecret;
  }

  public List<String> getAudiences() {
    return audiences;
  }

  public void setAudiences(List<String> audiences) {
    this.audiences = audiences;
  }

  public List<String> getScopes() {
    return scopes;
  }

  public void setScopes(List<String> scopes) {
    this.scopes = scopes;
  }

  public String getUsernameClaim() {
    return usernameClaim;
  }

  public void setUsernameClaim(String usernameClaim) {
    this.usernameClaim = usernameClaim;
  }

  public List<String> getRoleClaims() {
    return roleClaims;
  }

  public void setRoleClaims(List<String> roleClaims) {
    this.roleClaims = roleClaims;
  }

  public List<String> getAdminRoles() {
    return adminRoles;
  }

  public void setAdminRoles(List<String> adminRoles) {
    this.adminRoles = adminRoles;
  }

  public List<String> getRequiredRoles() {
    return requiredRoles;
  }

  public void setRequiredRoles(List<String> requiredRoles) {
    this.requiredRoles = requiredRoles;
  }

  public boolean isPasswordGrantEnabled() {
    return passwordGrantEnabled;
  }

  public void setPasswordGrantEnabled(boolean passwordGrantEnabled) {
    this.passwordGrantEnabled = passwordGrantEnabled;
  }
}

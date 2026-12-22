package org.dicoogle.auth.oidc;

import com.nimbusds.jose.util.JSONObjectUtils;
import java.io.IOException;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.text.ParseException;
import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.dicoogle.sdk.PluginMetadata;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.dicoogle.sdk.auth.BearerTokenAuthenticator;
import org.dicoogle.sdk.auth.LoginMethod;
import org.dicoogle.sdk.auth.PasswordAuthenticator;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * Authenticates users against an OpenID Connect provider such as Keycloak.
 *
 * <p>Accepts the provider's JWT access tokens as bearer tokens, and optionally forwards user name
 * and password logins to the provider's token endpoint (password grant).
 */
public class OidcAuthenticationBackend
    implements AuthenticationBackend, BearerTokenAuthenticator, PasswordAuthenticator {

  private static final Logger log = LoggerFactory.getLogger(OidcAuthenticationBackend.class);
  private static final Duration HTTP_TIMEOUT = Duration.ofSeconds(10);

  private final OidcAuthProperties properties;
  private final PluginMetadata metadata;
  private final HttpClient http;
  private volatile JwtDecoder decoder;
  private volatile String tokenEndpoint;

  public OidcAuthenticationBackend(OidcAuthProperties properties) {
    this(properties, null);
  }

  /**
   * Creates the backend.
   *
   * @param properties the settings
   * @param decoder a JWT decoder to use instead of one built from the issuer's metadata (tests)
   */
  OidcAuthenticationBackend(OidcAuthProperties properties, JwtDecoder decoder) {
    requireText(properties.getIssuerUri(), "app.auth.oidc.issuer-uri");
    requireText(properties.getClientId(), "app.auth.oidc.client-id");
    this.properties = properties;
    this.metadata = new PluginMetadata(properties.getId(), "OpenID Connect", "0.1.0", PLUGIN_TYPE);
    this.decoder = decoder;
    this.http = HttpClient.newBuilder().connectTimeout(HTTP_TIMEOUT).build();
  }

  @Override
  public PluginMetadata metadata() {
    return metadata;
  }

  @Override
  public LoginMethod loginMethod() {
    LoginMethod oidc =
        LoginMethod.oidc(
            properties.getId(),
            properties.getLabel(),
            properties.getIssuerUri(),
            properties.getClientId(),
            properties.getScopes());
    Map<String, Object> props = new LinkedHashMap<>(oidc.properties());
    props.put("passwordLogin", properties.isPasswordGrantEnabled());
    return new LoginMethod(oidc.backendId(), oidc.type(), oidc.label(), props);
  }

  @Override
  public Optional<AuthenticatedUser> authenticateToken(String token) {
    if (!looksLikeJwt(token)) {
      return Optional.empty();
    }
    Jwt jwt;
    try {
      jwt = decoder().decode(token);
    } catch (JwtException ex) {
      // not ours, expired or tampered with
      log.debug("Rejected bearer token: {}", ex.getMessage());
      return Optional.empty();
    }
    return toUser(jwt);
  }

  @Override
  public Optional<AuthenticatedUser> authenticate(String username, String password) {
    if (!properties.isPasswordGrantEnabled()) {
      return Optional.empty();
    }
    Map<String, String> form = new LinkedHashMap<>();
    form.put("grant_type", "password");
    form.put("client_id", properties.getClientId());
    if (properties.getClientSecret() != null && !properties.getClientSecret().isBlank()) {
      form.put("client_secret", properties.getClientSecret());
    }
    form.put("username", username);
    form.put("password", password);
    form.put("scope", String.join(" ", properties.getScopes()));

    HttpRequest request =
        HttpRequest.newBuilder(URI.create(tokenEndpoint()))
            .timeout(HTTP_TIMEOUT)
            .header("Content-Type", "application/x-www-form-urlencoded")
            .header("Accept", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(urlEncode(form)))
            .build();
    HttpResponse<String> response = send(request);
    if (response.statusCode() == 400 || response.statusCode() == 401) {
      // invalid_grant: wrong user name or password
      return Optional.empty();
    }
    if (response.statusCode() != 200) {
      throw new AuthenticationBackendException(
          "Token endpoint returned HTTP " + response.statusCode());
    }
    Object accessToken;
    try {
      accessToken = JSONObjectUtils.parse(response.body()).get("access_token");
    } catch (ParseException ex) {
      throw new AuthenticationBackendException("Malformed token endpoint response", ex);
    }
    if (!(accessToken instanceof String token)) {
      throw new AuthenticationBackendException("Token endpoint response has no access_token");
    }
    try {
      return toUser(decoder().decode(token));
    } catch (JwtException ex) {
      throw new AuthenticationBackendException("Provider issued an invalid access token", ex);
    }
  }

  Optional<AuthenticatedUser> toUser(Jwt jwt) {
    String username = jwt.getClaimAsString(properties.getUsernameClaim());
    if (username == null || username.isBlank()) {
      username = jwt.getSubject();
    }
    if (username == null || username.isBlank()) {
      log.debug("Rejected token without a user name");
      return Optional.empty();
    }

    Set<String> providerRoles = providerRoles(jwt.getClaims());
    if (!properties.getRequiredRoles().isEmpty()
        && properties.getRequiredRoles().stream().noneMatch(providerRoles::contains)) {
      log.debug("Rejected user '{}' without any of the required roles", username);
      return Optional.empty();
    }

    Set<String> roles = new LinkedHashSet<>();
    roles.add(AuthenticatedUser.USER_ROLE);
    if (properties.getAdminRoles().stream().anyMatch(providerRoles::contains)) {
      roles.add(AuthenticatedUser.ADMIN_ROLE);
    }

    Map<String, Object> attributes = new HashMap<>();
    attributes.put("sub", jwt.getSubject());
    attributes.put("providerRoles", List.copyOf(providerRoles));
    putIfPresent(attributes, "email", jwt.getClaimAsString("email"));
    if (jwt.getExpiresAt() != null) {
      attributes.put("expiresAt", jwt.getExpiresAt().toString());
    }
    return Optional.of(
        new AuthenticatedUser(
            username, properties.getId(), jwt.getClaimAsString("name"), roles, attributes));
  }

  Set<String> providerRoles(Map<String, Object> claims) {
    Set<String> roles = new LinkedHashSet<>();
    for (String path : properties.getRoleClaims()) {
      Object value = claims;
      for (String key : path.replace("{clientId}", properties.getClientId()).split("\\.")) {
        value = value instanceof Map<?, ?> map ? map.get(key) : null;
      }
      if (value instanceof Collection<?> values) {
        values.stream()
            .filter(String.class::isInstance)
            .map(String.class::cast)
            .forEach(roles::add);
      } else if (value instanceof String single) {
        roles.addAll(List.of(single.split("[\\s,]+")));
      }
    }
    roles.remove("");
    return roles;
  }

  private JwtDecoder decoder() {
    JwtDecoder current = decoder;
    if (current == null) {
      synchronized (this) {
        if (decoder == null) {
          // resolved lazily so Dicoogle starts even when the provider is down
          decoder = buildDecoder();
        }
        current = decoder;
      }
    }
    return current;
  }

  private JwtDecoder buildDecoder() {
    try {
      NimbusJwtDecoder built =
          NimbusJwtDecoder.withIssuerLocation(properties.getIssuerUri()).build();
      built.setJwtValidator(validator());
      return built;
    } catch (RuntimeException ex) {
      throw new AuthenticationBackendException(
          "Cannot load OpenID Connect metadata from " + properties.getIssuerUri(), ex);
    }
  }

  OAuth2TokenValidator<Jwt> validator() {
    List<String> audiences =
        properties.getAudiences().isEmpty()
            ? List.of(properties.getClientId())
            : properties.getAudiences();
    OAuth2TokenValidator<Jwt> audience =
        jwt -> {
          List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
          boolean ok =
              aud.stream().anyMatch(audiences::contains)
                  || properties.getClientId().equals(jwt.getClaimAsString("azp"));
          return ok
              ? OAuth2TokenValidatorResult.success()
              : OAuth2TokenValidatorResult.failure(
                  new OAuth2Error("invalid_token", "The token is not meant for Dicoogle", null));
        };
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(properties.getIssuerUri()), audience);
  }

  private String tokenEndpoint() {
    String endpoint = tokenEndpoint;
    if (endpoint == null) {
      String discovery =
          properties.getIssuerUri().replaceAll("/+$", "") + "/.well-known/openid-configuration";
      HttpResponse<String> response =
          send(HttpRequest.newBuilder(URI.create(discovery)).timeout(HTTP_TIMEOUT).GET().build());
      if (response.statusCode() != 200) {
        throw new AuthenticationBackendException(
            "OpenID Connect discovery returned HTTP " + response.statusCode());
      }
      try {
        Object value = JSONObjectUtils.parse(response.body()).get("token_endpoint");
        if (!(value instanceof String s) || s.isBlank()) {
          throw new AuthenticationBackendException("Discovery document has no token_endpoint");
        }
        endpoint = s;
      } catch (ParseException ex) {
        throw new AuthenticationBackendException("Malformed discovery document", ex);
      }
      tokenEndpoint = endpoint;
    }
    return endpoint;
  }

  private HttpResponse<String> send(HttpRequest request) {
    try {
      return http.send(request, HttpResponse.BodyHandlers.ofString());
    } catch (IOException ex) {
      throw new AuthenticationBackendException(
          "Cannot reach " + request.uri() + ": " + ex.getMessage(), ex);
    } catch (InterruptedException ex) {
      Thread.currentThread().interrupt();
      throw new AuthenticationBackendException("Interrupted", ex);
    }
  }

  private static boolean looksLikeJwt(String token) {
    return token.chars().filter(c -> c == '.').count() == 2;
  }

  private static String urlEncode(Map<String, String> form) {
    return form.entrySet().stream()
        .map(
            e ->
                URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)
                    + "="
                    + URLEncoder.encode(e.getValue(), StandardCharsets.UTF_8))
        .collect(Collectors.joining("&"));
  }

  private static void putIfPresent(Map<String, Object> map, String key, Object value) {
    if (value != null) {
      map.put(key, value);
    }
  }

  private static void requireText(String value, String name) {
    if (value == null || value.isBlank()) {
      throw new IllegalStateException(name + " must be set when the OIDC backend is enabled");
    }
  }
}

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
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Collection;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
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

  /** Renew access tokens this long before they expire, to absorb clock skew. */
  private static final Duration EXPIRY_MARGIN = Duration.ofSeconds(30);

  /** How long a session without a refresh token expiry is kept after its access token expires. */
  private static final Duration SESSION_RETENTION = Duration.ofHours(24);

  /** The user attribute naming the provider session of a password-grant login. */
  static final String SESSION_ATTRIBUTE = "oidcSession";

  private final OidcAuthProperties properties;
  private final PluginMetadata metadata;
  private final HttpClient http;
  private final Clock clock;
  private final Map<String, ProviderSession> sessions = new ConcurrentHashMap<>();
  private volatile JwtDecoder decoder;
  private volatile Map<String, Object> providerMetadata;

  public OidcAuthenticationBackend(OidcAuthProperties properties) {
    this(properties, null, Clock.systemUTC());
  }

  /**
   * Creates the backend.
   *
   * @param properties the settings
   * @param decoder a JWT decoder to use instead of one built from the issuer's metadata (tests)
   * @param clock the clock used to check session expiry (tests)
   */
  OidcAuthenticationBackend(OidcAuthProperties properties, JwtDecoder decoder, Clock clock) {
    requireText(properties.getIssuerUri(), "app.auth.oidc.issuer-uri");
    requireText(properties.getClientId(), "app.auth.oidc.client-id");
    this.properties = properties;
    this.metadata = new PluginMetadata(properties.getId(), "OpenID Connect", "0.1.0", PLUGIN_TYPE);
    this.decoder = decoder;
    this.clock = clock;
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
    Map<String, String> form = clientForm();
    form.put("grant_type", "password");
    form.put("username", username);
    form.put("password", password);
    form.put("scope", String.join(" ", properties.getScopes()));

    Optional<TokenResponse> tokens = requestTokens(form);
    if (tokens.isEmpty()) {
      // invalid_grant: wrong user name or password
      return Optional.empty();
    }
    purgeEndedSessions();
    String sessionId = UUID.randomUUID().toString();
    Optional<AuthenticatedUser> user = sessionUser(tokens.get(), sessionId);
    user.ifPresent(u -> sessions.put(sessionId, new ProviderSession(u, tokens.get(), now())));
    return user;
  }

  /**
   * Keeps a password-grant session in step with the provider: once the access token expires it is
   * renewed with the refresh token, which picks up role changes and fails if the user was disabled
   * or logged out at the provider.
   */
  @Override
  public Optional<AuthenticatedUser> refresh(AuthenticatedUser cached) {
    Object sessionId = cached.attributes().get(SESSION_ATTRIBUTE);
    if (!(sessionId instanceof String sid)) {
      return Optional.of(cached);
    }
    ProviderSession session = sessions.get(sid);
    if (session == null) {
      return Optional.empty();
    }
    if (!session.accessExpired(now())) {
      return Optional.of(session.user());
    }
    synchronized (session) {
      ProviderSession current = sessions.get(sid);
      if (current == null) {
        return Optional.empty();
      }
      if (!current.accessExpired(now())) {
        return Optional.of(current.user());
      }
      if (current.tokens().refreshToken() == null) {
        sessions.remove(sid);
        return Optional.empty();
      }
      Map<String, String> form = clientForm();
      form.put("grant_type", "refresh_token");
      form.put("refresh_token", current.tokens().refreshToken());
      // provider unreachable: AuthenticationBackendException, the Dicoogle session is kept
      Optional<TokenResponse> renewed = requestTokens(form);
      Optional<AuthenticatedUser> user = renewed.flatMap(t -> sessionUser(t, sid));
      if (user.isEmpty()) {
        // session ended at the provider, user disabled, or no longer holds a required role
        sessions.remove(sid);
        return Optional.empty();
      }
      sessions.put(sid, new ProviderSession(user.get(), renewed.get(), now()));
      return user;
    }
  }

  /** Ends the provider session behind a password-grant login. */
  @Override
  public void logout(AuthenticatedUser user) {
    Object sessionId = user.attributes().get(SESSION_ATTRIBUTE);
    ProviderSession session = sessionId instanceof String sid ? sessions.remove(sid) : null;
    if (session == null || session.tokens().refreshToken() == null) {
      return;
    }
    Map<String, String> form = clientForm();
    String endpoint = endpoint("end_session_endpoint");
    if (endpoint != null) {
      // Keycloak ends the session when given the refresh token
      form.put("refresh_token", session.tokens().refreshToken());
    } else {
      endpoint = endpoint("revocation_endpoint");
      if (endpoint == null) {
        log.debug("Provider has no end_session_endpoint or revocation_endpoint");
        return;
      }
      form.put("token", session.tokens().refreshToken());
      form.put("token_type_hint", "refresh_token");
    }
    HttpResponse<String> response = send(post(endpoint, form));
    if (response.statusCode() / 100 != 2) {
      throw new AuthenticationBackendException(
          "Provider logout returned HTTP " + response.statusCode());
    }
  }

  private Optional<AuthenticatedUser> sessionUser(TokenResponse tokens, String sessionId) {
    Jwt jwt;
    try {
      jwt = decoder().decode(tokens.accessToken());
    } catch (JwtException ex) {
      throw new AuthenticationBackendException("Provider issued an invalid access token", ex);
    }
    return toUser(jwt)
        .map(
            u -> {
              Map<String, Object> attributes = new HashMap<>(u.attributes());
              attributes.put(SESSION_ATTRIBUTE, sessionId);
              return new AuthenticatedUser(
                  u.username(), u.backendId(), u.displayName(), u.roles(), attributes);
            });
  }

  /** Calls the token endpoint; empty when the provider rejects the grant (HTTP 400/401). */
  private Optional<TokenResponse> requestTokens(Map<String, String> form) {
    String endpoint = endpoint("token_endpoint");
    if (endpoint == null) {
      throw new AuthenticationBackendException("Discovery document has no token_endpoint");
    }
    HttpResponse<String> response = send(post(endpoint, form));
    if (response.statusCode() == 400 || response.statusCode() == 401) {
      return Optional.empty();
    }
    if (response.statusCode() != 200) {
      throw new AuthenticationBackendException(
          "Token endpoint returned HTTP " + response.statusCode());
    }
    Map<String, Object> body;
    try {
      body = JSONObjectUtils.parse(response.body());
    } catch (ParseException ex) {
      throw new AuthenticationBackendException("Malformed token endpoint response", ex);
    }
    if (!(body.get("access_token") instanceof String accessToken)) {
      throw new AuthenticationBackendException("Token endpoint response has no access_token");
    }
    String refreshToken = body.get("refresh_token") instanceof String r ? r : null;
    long refreshExpiresIn = body.get("refresh_expires_in") instanceof Number n ? n.longValue() : 0L;
    return Optional.of(new TokenResponse(accessToken, refreshToken, refreshExpiresIn));
  }

  private void purgeEndedSessions() {
    Instant now = now();
    sessions.values().removeIf(session -> session.ended(now));
  }

  private Map<String, String> clientForm() {
    Map<String, String> form = new LinkedHashMap<>();
    form.put("client_id", properties.getClientId());
    if (properties.getClientSecret() != null && !properties.getClientSecret().isBlank()) {
      form.put("client_secret", properties.getClientSecret());
    }
    return form;
  }

  private HttpRequest post(String endpoint, Map<String, String> form) {
    return HttpRequest.newBuilder(URI.create(endpoint))
        .timeout(HTTP_TIMEOUT)
        .header("Content-Type", "application/x-www-form-urlencoded")
        .header("Accept", "application/json")
        .POST(HttpRequest.BodyPublishers.ofString(urlEncode(form)))
        .build();
  }

  private Instant now() {
    return clock.instant();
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
    putIfPresent(attributes, "sub", jwt.getSubject());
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
      // split first: a client id may itself contain dots
      for (String segment : path.split("\\.")) {
        String key = segment.replace("{clientId}", properties.getClientId());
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
    List<String> audiences = List.copyOf(properties.getAudiences());
    String clientId = properties.getClientId();
    OAuth2TokenValidator<Jwt> audience =
        jwt -> {
          List<String> aud = jwt.getAudience() == null ? List.of() : jwt.getAudience();
          // explicit audiences are strict; otherwise the token must be for, or issued to, Dicoogle
          boolean ok =
              audiences.isEmpty()
                  ? aud.contains(clientId) || clientId.equals(jwt.getClaimAsString("azp"))
                  : aud.stream().anyMatch(audiences::contains);
          return ok
              ? OAuth2TokenValidatorResult.success()
              : OAuth2TokenValidatorResult.failure(
                  new OAuth2Error("invalid_token", "The token is not meant for Dicoogle", null));
        };
    return new DelegatingOAuth2TokenValidator<>(
        JwtValidators.createDefaultWithIssuer(properties.getIssuerUri()), audience);
  }

  /** An endpoint from the provider's discovery document, or null if it has none. */
  private String endpoint(String name) {
    Map<String, Object> discovered = providerMetadata;
    if (discovered == null) {
      String discovery =
          properties.getIssuerUri().replaceAll("/+$", "") + "/.well-known/openid-configuration";
      HttpResponse<String> response =
          send(HttpRequest.newBuilder(URI.create(discovery)).timeout(HTTP_TIMEOUT).GET().build());
      if (response.statusCode() != 200) {
        throw new AuthenticationBackendException(
            "OpenID Connect discovery returned HTTP " + response.statusCode());
      }
      try {
        discovered =
            Collections.unmodifiableMap(new HashMap<>(JSONObjectUtils.parse(response.body())));
      } catch (ParseException ex) {
        throw new AuthenticationBackendException("Malformed discovery document", ex);
      }
      providerMetadata = discovered;
    }
    return discovered.get(name) instanceof String value && !value.isBlank() ? value : null;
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

  private record TokenResponse(String accessToken, String refreshToken, long refreshExpiresIn) {}

  /** A password-grant login: the latest user and tokens from the provider. */
  private record ProviderSession(AuthenticatedUser user, TokenResponse tokens, Instant since) {

    Instant accessExpiresAt() {
      Object value = user.attributes().get("expiresAt");
      return value instanceof String s ? Instant.parse(s) : since;
    }

    boolean accessExpired(Instant now) {
      return !now.isBefore(accessExpiresAt().minus(EXPIRY_MARGIN));
    }

    /** Whether the session can no longer be renewed and may be forgotten. */
    boolean ended(Instant now) {
      if (tokens.refreshToken() == null) {
        return accessExpired(now);
      }
      Instant until =
          tokens.refreshExpiresIn() > 0
              ? since.plusSeconds(tokens.refreshExpiresIn())
              : accessExpiresAt().plus(SESSION_RETENTION);
      return now.isAfter(until);
    }
  }
}

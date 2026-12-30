package org.dicoogle.auth.oidc;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.dicoogle.sdk.auth.LoginMethod;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

class OidcAuthenticationBackendTest {

  private static final String ISSUER = "https://sso.example.org/realms/dicoogle";
  private static RSAKey key;
  private static RSAKey otherKey;
  private HttpServer server;

  @BeforeAll
  static void keys() throws Exception {
    key = new RSAKeyGenerator(2048).keyID("k1").generate();
    otherKey = new RSAKeyGenerator(2048).keyID("k2").generate();
  }

  @AfterEach
  void stopServer() {
    if (server != null) {
      server.stop(0);
    }
  }

  @Test
  void acceptsKeycloakAccessTokenAndMapsRoles() throws Exception {
    var backend = backend(properties(ISSUER));
    String token =
        sign(
            key,
            c ->
                c.claim("preferred_username", "alice")
                    .claim("name", "Alice A.")
                    .claim("email", "alice@example.org")
                    .claim("realm_access", Map.of("roles", List.of("offline_access")))
                    .claim(
                        "resource_access",
                        Map.of("dicoogle", Map.of("roles", List.of("dicoogle-admin")))));

    AuthenticatedUser user = backend.authenticateToken(token).orElseThrow();

    assertEquals("alice", user.username());
    assertEquals("Alice A.", user.displayName());
    assertEquals("keycloak", user.backendId());
    assertTrue(user.isAdmin());
    assertEquals("alice@example.org", user.attributes().get("email"));
  }

  @Test
  void regularUserIsNotAdmin() throws Exception {
    var backend = backend(properties(ISSUER));
    String token =
        sign(key, c -> c.claim("preferred_username", "bob").claim("realm_access", Map.of()));

    AuthenticatedUser user = backend.authenticateToken(token).orElseThrow();

    assertFalse(user.isAdmin());
    assertEquals(java.util.Set.of(AuthenticatedUser.USER_ROLE), user.roles());
  }

  @Test
  void rejectsInvalidTokens() throws Exception {
    var backend = backend(properties(ISSUER));

    assertTrue(backend.authenticateToken("not-a-jwt").isEmpty());
    assertTrue(
        backend
            .authenticateToken(sign(otherKey, c -> c.claim("preferred_username", "eve")))
            .isEmpty(),
        "wrong signature");
    assertTrue(
        backend
            .authenticateToken(
                sign(
                    key,
                    c ->
                        c.claim("preferred_username", "eve")
                            .expirationTime(Date.from(Instant.now().minusSeconds(600)))))
            .isEmpty(),
        "expired");
    assertTrue(
        backend
            .authenticateToken(
                sign(key, c -> c.claim("preferred_username", "eve").issuer("https://evil")))
            .isEmpty(),
        "wrong issuer");
    assertTrue(
        backend
            .authenticateToken(
                sign(
                    key,
                    c -> c.claim("preferred_username", "eve").audience("other").claim("azp", "x")))
            .isEmpty(),
        "wrong audience");
  }

  @Test
  void requiredRolesRestrictAccess() throws Exception {
    OidcAuthProperties props = properties(ISSUER);
    props.setRequiredRoles(List.of("dicoogle-user"));
    var backend = backend(props);

    assertTrue(
        backend.authenticateToken(sign(key, c -> c.claim("preferred_username", "bob"))).isEmpty());
    assertTrue(
        backend
            .authenticateToken(
                sign(
                    key,
                    c ->
                        c.claim("preferred_username", "bob")
                            .claim("realm_access", Map.of("roles", List.of("dicoogle-user")))))
            .isPresent());
  }

  @Test
  void passwordGrantGoesToTheTokenEndpoint() throws Exception {
    var provider = new FakeProvider();
    var backend = provider.backend();

    assertTrue(backend.authenticate("alice", "pw").orElseThrow().isAdmin());
    assertTrue(provider.lastForm("/token").contains("grant_type=password"));
    assertTrue(provider.lastForm("/token").contains("username=alice"));
    assertTrue(backend.authenticate("alice", "wrong").isEmpty());
  }

  @Test
  void passwordSessionIsRenewedWhenTheAccessTokenExpires() throws Exception {
    var provider = new FakeProvider();
    var backend = provider.backend();
    AuthenticatedUser user = backend.authenticate("alice", "pw").orElseThrow();
    int calls = provider.tokenCalls;

    assertTrue(backend.refresh(user).isPresent(), "still valid: no call to the provider");
    assertEquals(calls, provider.tokenCalls);

    provider.clock.advance(Duration.ofMinutes(10));
    provider.admin = false;
    AuthenticatedUser renewed = backend.refresh(user).orElseThrow();
    assertTrue(provider.lastForm("/token").contains("grant_type=refresh_token"));
    assertTrue(provider.lastForm("/token").contains("refresh_token=rt-1"));
    assertFalse(renewed.isAdmin(), "roles picked up from the renewed token");
  }

  @Test
  void passwordSessionEndsWhenTheProviderRefusesToRenewIt() throws Exception {
    var provider = new FakeProvider();
    var backend = provider.backend();
    AuthenticatedUser user = backend.authenticate("alice", "pw").orElseThrow();

    provider.clock.advance(Duration.ofMinutes(10));
    provider.refreshAccepted = false;

    assertTrue(backend.refresh(user).isEmpty());
  }

  @Test
  void passwordSessionIsKeptWhenTheProviderIsDown() throws Exception {
    var provider = new FakeProvider();
    var backend = provider.backend();
    AuthenticatedUser user = backend.authenticate("alice", "pw").orElseThrow();

    provider.clock.advance(Duration.ofMinutes(10));
    provider.down = true;
    assertThrows(AuthenticationBackendException.class, () -> backend.refresh(user));

    provider.down = false;
    assertTrue(backend.refresh(user).isPresent());
  }

  @Test
  void logoutEndsTheProviderSession() throws Exception {
    var provider = new FakeProvider();
    var backend = provider.backend();
    AuthenticatedUser user = backend.authenticate("alice", "pw").orElseThrow();

    backend.logout(user);

    assertTrue(provider.lastForm("/logout").contains("refresh_token=rt-1"));
    assertTrue(provider.lastForm("/logout").contains("client_id=dicoogle"));
    assertTrue(backend.refresh(user).isEmpty());
  }

  @Test
  void logoutOfABearerTokenUserDoesNothing() throws Exception {
    var backend = backend(properties(ISSUER));
    AuthenticatedUser user =
        backend
            .authenticateToken(sign(key, c -> c.claim("preferred_username", "bob")))
            .orElseThrow();

    backend.logout(user);
    assertTrue(backend.refresh(user).isPresent());
  }

  @Test
  void explicitAudiencesAreStrict() throws Exception {
    OidcAuthProperties props = properties(ISSUER);
    props.setAudiences(List.of("dicoogle-api"));
    var backend = backend(props);

    assertTrue(
        backend.authenticateToken(sign(key, c -> c.claim("preferred_username", "eve"))).isEmpty(),
        "azp matching the client id no longer bypasses the audience");
    assertTrue(
        backend
            .authenticateToken(
                sign(key, c -> c.claim("preferred_username", "bob").audience("dicoogle-api")))
            .isPresent());
  }

  @Test
  void clientRolesWorkWithDotsInTheClientId() throws Exception {
    OidcAuthProperties props = properties(ISSUER);
    props.setClientId("org.dicoogle.web");
    var backend = backend(props);
    String token =
        sign(
            key,
            c ->
                c.claim("preferred_username", "alice")
                    .claim("azp", "org.dicoogle.web")
                    .claim(
                        "resource_access",
                        Map.of("org.dicoogle.web", Map.of("roles", List.of("dicoogle-admin")))));

    assertTrue(backend.authenticateToken(token).orElseThrow().isAdmin());
  }

  @Test
  void tokenWithoutSubjectIsAccepted() throws Exception {
    var backend = backend(properties(ISSUER));
    String token = sign(key, c -> c.subject(null).claim("preferred_username", "alice"));

    AuthenticatedUser user = backend.authenticateToken(token).orElseThrow();
    assertEquals("alice", user.username());
    assertFalse(user.attributes().containsKey("sub"));
  }

  @Test
  void passwordGrantIsOffByDefault() {
    var backend = backend(properties(ISSUER));
    assertTrue(backend.authenticate("alice", "pw").isEmpty());
  }

  @Test
  void unreachableProviderIsABackendFailure() {
    OidcAuthProperties props = properties("http://127.0.0.1:1/realms/x");
    props.setPasswordGrantEnabled(true);
    var backend = backend(props);
    assertThrows(AuthenticationBackendException.class, () -> backend.authenticate("a", "b"));
  }

  @Test
  void loginMethodDescribesTheOidcClient() {
    LoginMethod method = backend(properties(ISSUER)).loginMethod();
    assertEquals(LoginMethod.Type.OIDC, method.type());
    assertEquals(ISSUER, method.properties().get("issuer"));
    assertEquals("dicoogle", method.properties().get("clientId"));
    assertEquals(false, method.properties().get("passwordLogin"));
  }

  @Test
  void requiresIssuerAndClientId() {
    assertThrows(
        IllegalStateException.class, () -> new OidcAuthenticationBackend(new OidcAuthProperties()));
  }

  private static OidcAuthProperties properties(String issuer) {
    OidcAuthProperties props = new OidcAuthProperties();
    props.setEnabled(true);
    props.setId("keycloak");
    props.setIssuerUri(issuer);
    props.setClientId("dicoogle");
    return props;
  }

  private static OidcAuthenticationBackend backend(OidcAuthProperties props) {
    return new OidcAuthenticationBackend(props, decoder(props), Clock.systemUTC());
  }

  private static NimbusJwtDecoder decoder(OidcAuthProperties props) {
    try {
      NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
      decoder.setJwtValidator(
          new OidcAuthenticationBackend(props, decoder, Clock.systemUTC()).validator());
      return decoder;
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  private static String sign(RSAKey signingKey, Consumer<JWTClaimsSet.Builder> customizer)
      throws Exception {
    return sign(signingKey, ISSUER, customizer);
  }

  private static String sign(
      RSAKey signingKey, String issuer, Consumer<JWTClaimsSet.Builder> customizer)
      throws Exception {
    JWTClaimsSet.Builder claims =
        new JWTClaimsSet.Builder()
            .issuer(issuer)
            .subject("0b6e-uuid")
            .audience("account")
            .claim("azp", "dicoogle")
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(300)));
    customizer.accept(claims);
    SignedJWT jwt =
        new SignedJWT(
            new JWSHeader.Builder(JWSAlgorithm.RS256).keyID(signingKey.getKeyID()).build(),
            claims.build());
    jwt.sign(new RSASSASigner(signingKey));
    return jwt.serialize();
  }

  /** A clock the test moves forward. */
  static class TestClock extends Clock {

    private volatile Instant now = Instant.now();

    void advance(Duration duration) {
      now = now.plus(duration);
    }

    @Override
    public Instant instant() {
      return now;
    }

    @Override
    public ZoneId getZone() {
      return ZoneOffset.UTC;
    }

    @Override
    public Clock withZone(ZoneId zone) {
      return this;
    }
  }

  /** A fake Keycloak realm: discovery, token endpoint (password, refresh_token) and logout. */
  class FakeProvider {

    final TestClock clock = new TestClock();
    final String issuer;
    final Map<String, String> forms = new ConcurrentHashMap<>();
    volatile boolean admin = true;
    volatile boolean refreshAccepted = true;
    volatile boolean down;
    volatile int tokenCalls;

    FakeProvider() throws Exception {
      server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
      String base = "http://127.0.0.1:" + server.getAddress().getPort();
      issuer = base + "/realms/dicoogle";
      server.createContext(
          "/realms/dicoogle/.well-known/openid-configuration",
          exchange ->
              respond(
                  exchange,
                  200,
                  "{\"issuer\":\"%s\",\"token_endpoint\":\"%s/token\",\"end_session_endpoint\":\"%s/logout\"}"
                      .formatted(issuer, issuer, issuer)));
      server.createContext(
          "/realms/dicoogle/token",
          exchange -> {
            String form = new String(exchange.getRequestBody().readAllBytes());
            forms.put("/token", form);
            tokenCalls++;
            if (down) {
              respond(exchange, 503, "{}");
              return;
            }
            boolean ok =
                form.contains("grant_type=password")
                    ? form.contains("password=pw")
                    : refreshAccepted && form.contains("refresh_token=rt-1");
            respond(
                exchange,
                ok ? 200 : 400,
                ok
                    ? "{\"access_token\":\"%s\",\"refresh_token\":\"rt-1\",\"refresh_expires_in\":1800}"
                        .formatted(accessToken())
                    : "{\"error\":\"invalid_grant\"}");
          });
      server.createContext(
          "/realms/dicoogle/logout",
          exchange -> {
            forms.put("/logout", new String(exchange.getRequestBody().readAllBytes()));
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
          });
      server.start();
    }

    OidcAuthenticationBackend backend() {
      OidcAuthProperties props = properties(issuer);
      props.setPasswordGrantEnabled(true);
      return new OidcAuthenticationBackend(props, decoder(props), clock);
    }

    String lastForm(String path) {
      return forms.getOrDefault(path, "");
    }

    private String accessToken() {
      try {
        // signed with the real clock (the decoder checks it); expires before the test clock moves
        return sign(
            key,
            issuer,
            c ->
                c.claim("preferred_username", "alice")
                    .claim(
                        "realm_access",
                        Map.of("roles", admin ? List.of("dicoogle-admin") : List.of())));
      } catch (Exception ex) {
        throw new IllegalStateException(ex);
      }
    }

    private void respond(com.sun.net.httpserver.HttpExchange exchange, int status, String body)
        throws java.io.IOException {
      byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
      exchange.sendResponseHeaders(status, bytes.length);
      exchange.getResponseBody().write(bytes);
      exchange.close();
    }
  }
}

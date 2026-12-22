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
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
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
    AtomicReference<String> form = new AtomicReference<>();
    String issuer = startProvider(form);
    OidcAuthProperties props = properties(issuer);
    props.setPasswordGrantEnabled(true);
    var backend = new OidcAuthenticationBackend(props, decoder(props));

    assertTrue(backend.authenticate("alice", "pw").orElseThrow().isAdmin());
    assertTrue(form.get().contains("grant_type=password"));
    assertTrue(form.get().contains("username=alice"));
    assertTrue(backend.authenticate("alice", "wrong").isEmpty());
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
    var backend = new OidcAuthenticationBackend(props, decoder(props));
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
    return new OidcAuthenticationBackend(props, decoder(props));
  }

  private static NimbusJwtDecoder decoder(OidcAuthProperties props) {
    try {
      NimbusJwtDecoder decoder = NimbusJwtDecoder.withPublicKey(key.toRSAPublicKey()).build();
      decoder.setJwtValidator(new OidcAuthenticationBackend(props, decoder).validator());
      return decoder;
    } catch (Exception ex) {
      throw new IllegalStateException(ex);
    }
  }

  private String sign(RSAKey signingKey, Consumer<JWTClaimsSet.Builder> customizer)
      throws Exception {
    return sign(signingKey, ISSUER, customizer);
  }

  private String sign(RSAKey signingKey, String issuer, Consumer<JWTClaimsSet.Builder> customizer)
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

  /** Starts a fake provider; the token it issues must carry the provider's own issuer. */
  private String startProvider(AtomicReference<String> form) throws Exception {
    server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
    String issuer = "http://127.0.0.1:" + server.getAddress().getPort() + "/realms/dicoogle";
    String token =
        sign(
            key,
            issuer,
            c ->
                c.claim("preferred_username", "alice")
                    .claim("realm_access", Map.of("roles", List.of("dicoogle-admin"))));
    server.createContext(
        "/realms/dicoogle/.well-known/openid-configuration",
        exchange -> {
          byte[] body =
              ("{\"issuer\":\"" + issuer + "\",\"token_endpoint\":\"" + issuer + "/token\"}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(200, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.createContext(
        "/realms/dicoogle/token",
        exchange -> {
          String request = new String(exchange.getRequestBody().readAllBytes());
          form.set(request);
          boolean ok = request.contains("password=pw");
          byte[] body =
              (ok
                      ? "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\"}"
                      : "{\"error\":\"invalid_grant\"}")
                  .getBytes(StandardCharsets.UTF_8);
          exchange.sendResponseHeaders(ok ? 200 : 401, body.length);
          exchange.getResponseBody().write(body);
          exchange.close();
        });
    server.start();
    return issuer;
  }
}

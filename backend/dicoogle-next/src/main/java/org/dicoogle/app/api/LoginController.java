package org.dicoogle.app.api;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.dicoogle.app.auth.AuthenticationService;
import org.dicoogle.app.auth.TokenEntry;
import org.dicoogle.app.auth.TokenService;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.LoginMethod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class LoginController {

  private static final Logger log = LoggerFactory.getLogger(LoginController.class);
  private static final ObjectMapper MAPPER = new ObjectMapper();
  private static final String ROLE_PREFIX = "ROLE_";

  private final AuthenticationService authenticationService;
  private final TokenService tokenService;

  public LoginController(AuthenticationService authenticationService, TokenService tokenService) {
    this.authenticationService = authenticationService;
    this.tokenService = tokenService;
  }

  @PostMapping(value = "/login", consumes = MediaType.ALL_VALUE)
  @Operation(summary = "Authenticate and receive a bearer token")
  public ResponseEntity<Map<String, Object>> login(
      HttpServletRequest request,
      @RequestParam(required = false) String username,
      @RequestParam(required = false) String password) {
    String user = username;
    String pass = password;

    if (isBlank(user) || isBlank(pass)) {
      Map<String, String> body = readJsonBody(request);
      if (body != null) {
        if (isBlank(user)) {
          user = body.get("username");
        }
        if (isBlank(pass)) {
          pass = body.get("password");
        }
      }
    }

    if (isBlank(user) || isBlank(pass)) {
      return ResponseEntity.badRequest()
          .body(Map.of("success", false, "error", "missing username or password"));
    }
    Optional<AuthenticatedUser> authenticated =
        authenticationService.authenticatePassword(user, pass);
    if (authenticated.isEmpty()) {
      return ResponseEntity.status(401)
          .body(Map.of("success", false, "error", "invalid credentials"));
    }
    AuthenticatedUser principal = authenticated.get();
    String token = tokenService.createToken(principal);
    return ResponseEntity.ok(
        Map.of(
            "user",
            principal.username(),
            "admin",
            principal.isAdmin(),
            "roles",
            List.copyOf(principal.roles()),
            "token",
            token));
  }

  @GetMapping("/login")
  @Operation(summary = "Get current user info from bearer token")
  public ResponseEntity<Map<String, Object>> loginStatus(Authentication auth) {
    if (auth == null || !auth.isAuthenticated()) {
      return ResponseEntity.ok(Map.of("success", false));
    }
    List<String> roles =
        auth.getAuthorities().stream()
            .map(a -> a.getAuthority())
            .filter(a -> a.startsWith(ROLE_PREFIX))
            .map(a -> a.substring(ROLE_PREFIX.length()).toLowerCase(Locale.ROOT))
            .toList();
    boolean admin = roles.contains(AuthenticatedUser.ADMIN_ROLE);
    return ResponseEntity.ok(Map.of("user", auth.getName(), "admin", admin, "roles", roles));
  }

  @GetMapping("/auth/methods")
  @Operation(summary = "List the ways a user can sign in")
  public List<LoginMethod> loginMethods() {
    return authenticationService.loginMethods();
  }

  @PostMapping("/logout")
  @Operation(summary = "End the current session")
  public ResponseEntity<Map<String, Object>> logout(HttpServletRequest request) {
    String token = sessionToken(request);
    if (token != null) {
      TokenEntry entry = tokenService.validateToken(token);
      tokenService.revokeToken(token);
      if (entry != null) {
        authenticationService.logout(entry.getUser());
      }
    }
    // tokens issued by an external provider are not held by Dicoogle: they stay valid until they
    // expire, and the client ends the session at the provider
    return ResponseEntity.ok(Map.of("success", true));
  }

  /** The token as {@code TokenAuthenticationFilter} reads it: header first, then query string. */
  private static String sessionToken(HttpServletRequest request) {
    String header = request.getHeader("Authorization");
    if (header != null && !header.isBlank()) {
      if (header.startsWith("Basic ")) {
        return null;
      }
      String token = (header.startsWith("Bearer ") ? header.substring(7) : header).trim();
      return token.isEmpty() ? null : token;
    }
    String token = request.getParameter("token");
    return token == null || token.isBlank() ? null : token;
  }

  @SuppressWarnings("unchecked")
  private Map<String, String> readJsonBody(HttpServletRequest request) {
    String contentType = request.getContentType();
    if (contentType == null || !contentType.contains(MediaType.APPLICATION_JSON_VALUE)) {
      return null;
    }
    try {
      return MAPPER.readValue(request.getInputStream(), Map.class);
    } catch (IOException e) {
      log.debug("Failed to read JSON login body", e);
      return null;
    }
  }

  private static boolean isBlank(String s) {
    return s == null || s.isBlank();
  }
}

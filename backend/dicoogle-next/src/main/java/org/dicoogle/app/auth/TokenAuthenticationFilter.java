package org.dicoogle.app.auth;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.Optional;
import org.dicoogle.sdk.auth.AuthenticatedUser;
import org.dicoogle.sdk.auth.AuthenticationBackendException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Authenticates requests with a Dicoogle session token, an external bearer token accepted by a
 * backend, or (optionally) HTTP Basic credentials.
 */
public class TokenAuthenticationFilter extends OncePerRequestFilter {

  private final TokenService tokenService;
  private final AuthenticationService authenticationService;
  private final boolean basicAuthEnabled;

  public TokenAuthenticationFilter(
      TokenService tokenService,
      AuthenticationService authenticationService,
      boolean basicAuthEnabled) {
    this.tokenService = tokenService;
    this.authenticationService = authenticationService;
    this.basicAuthEnabled = basicAuthEnabled;
  }

  @Override
  protected void doFilterInternal(
      HttpServletRequest request, HttpServletResponse response, FilterChain chain)
      throws ServletException, IOException {

    Optional<AuthenticatedUser> user = Optional.empty();
    String header = request.getHeader("Authorization");
    if (header != null && !header.isBlank()) {
      if (header.startsWith("Bearer ")) {
        user = authenticateWithToken(header.substring(7).trim());
      } else if (header.startsWith("Basic ")) {
        if (basicAuthEnabled) {
          user = authenticateWithBasic(header.substring(6).trim());
        }
      } else {
        // dicoogle-client sends bare tokens without "Bearer " prefix
        user = authenticateWithToken(header.trim());
      }
    } else {
      String token = request.getParameter("token");
      if (token != null && !token.isBlank()) {
        user = authenticateWithToken(token);
      }
    }
    user.ifPresent(
        u ->
            SecurityContextHolder.getContext()
                .setAuthentication(new DicoogleAuthenticationToken(u)));
    chain.doFilter(request, response);
  }

  private Optional<AuthenticatedUser> authenticateWithToken(String token) {
    if (token.isBlank()) {
      return Optional.empty();
    }
    TokenEntry entry = tokenService.validateToken(token);
    if (entry != null) {
      Optional<AuthenticatedUser> current;
      try {
        current = authenticationService.refresh(entry.getUser());
      } catch (AuthenticationBackendException ex) {
        // temporary backend failure: refuse this request but keep the session
        return Optional.empty();
      }
      if (current.isEmpty()) {
        // user deleted or disabled — the session is no longer valid
        tokenService.revokeToken(token);
      }
      return current;
    }
    return authenticationService.authenticateBearer(token);
  }

  private Optional<AuthenticatedUser> authenticateWithBasic(String encoded) {
    if (encoded.isBlank()) {
      return Optional.empty();
    }
    String decoded;
    try {
      decoded = new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
    } catch (IllegalArgumentException ex) {
      // malformed Basic header — treat as unauthenticated
      return Optional.empty();
    }
    int colon = decoded.indexOf(':');
    if (colon <= 0 || colon >= decoded.length() - 1) {
      return Optional.empty();
    }
    return authenticationService.authenticatePassword(
        decoded.substring(0, colon), decoded.substring(colon + 1));
  }
}

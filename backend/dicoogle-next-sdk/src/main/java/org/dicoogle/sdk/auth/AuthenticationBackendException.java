package org.dicoogle.sdk.auth;

/**
 * Thrown by an {@link AuthenticationBackend} that cannot decide, for example because its identity
 * provider is unreachable. Unlike rejected credentials, this is logged and the next backend is
 * tried.
 */
public class AuthenticationBackendException extends RuntimeException {

  public AuthenticationBackendException(String message) {
    super(message);
  }

  public AuthenticationBackendException(String message, Throwable cause) {
    super(message, cause);
  }
}

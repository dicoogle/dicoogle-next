package org.dicoogle.app.dto;

import org.dicoogle.sdk.auth.AuthenticatedUser;

public record UserResponse(String username) {
  public static UserResponse from(AuthenticatedUser user) {
    return new UserResponse(user.username());
  }
}

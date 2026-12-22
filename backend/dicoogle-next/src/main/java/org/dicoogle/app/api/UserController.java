package org.dicoogle.app.api;

import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import java.util.List;
import java.util.Map;
import org.dicoogle.app.auth.AuthenticationService;
import org.dicoogle.app.dto.UserResponse;
import org.dicoogle.sdk.auth.UserDirectory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
@RequestMapping("/user")
public class UserController {

  private final AuthenticationService authenticationService;

  public UserController(AuthenticationService authenticationService) {
    this.authenticationService = authenticationService;
  }

  @GetMapping
  @Operation(summary = "List all users", security = @SecurityRequirement(name = "bearerAuth"))
  public ResponseEntity<Map<String, List<UserResponse>>> list() {
    List<UserResponse> users = directory().listUsers().stream().map(UserResponse::from).toList();
    return ResponseEntity.ok(Map.of("users", users));
  }

  @PostMapping
  @Operation(summary = "Create a user", security = @SecurityRequirement(name = "bearerAuth"))
  public ResponseEntity<Map<String, Object>> create(
      @RequestParam String username,
      @RequestParam String password,
      @RequestParam(required = false, defaultValue = "false") boolean admin) {
    directory().createUser(username, password, admin);
    return ResponseEntity.ok(Map.of("success", true));
  }

  @DeleteMapping("/{username}")
  @Operation(summary = "Delete a user", security = @SecurityRequirement(name = "bearerAuth"))
  public ResponseEntity<Map<String, Object>> delete(@PathVariable String username) {
    directory().deleteUser(username);
    return ResponseEntity.ok(Map.of("success", true));
  }

  private UserDirectory directory() {
    return authenticationService
        .userDirectory()
        .orElseThrow(
            () ->
                new ResponseStatusException(
                    HttpStatus.NOT_IMPLEMENTED,
                    "No enabled authentication backend supports managing users"));
  }
}

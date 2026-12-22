package org.dicoogle.app.auth;

import java.util.List;
import org.dicoogle.app.users.UserService;
import org.dicoogle.sdk.auth.AuthenticationBackend;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(AuthProperties.class)
public class AuthConfig {

  @Bean
  @ConditionalOnProperty(
      prefix = "app.auth.local",
      name = "enabled",
      havingValue = "true",
      matchIfMissing = true)
  LocalAuthenticationBackend localAuthenticationBackend(UserService userService) {
    return new LocalAuthenticationBackend(userService);
  }

  @Bean
  AuthenticationService authenticationService(
      List<AuthenticationBackend> backends, AuthProperties properties) {
    return new AuthenticationService(backends, properties.getBackends());
  }

  @Bean
  TokenService tokenService(AuthProperties properties) {
    return new TokenService(properties.getTokenTtl());
  }
}

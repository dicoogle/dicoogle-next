package org.dicoogle.auth.oidc;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
@EnableConfigurationProperties(OidcAuthProperties.class)
public class OidcAuthConfig {

  @Bean
  @ConditionalOnProperty(prefix = "app.auth.oidc", name = "enabled", havingValue = "true")
  OidcAuthenticationBackend oidcAuthenticationBackend(OidcAuthProperties properties) {
    return new OidcAuthenticationBackend(properties);
  }
}

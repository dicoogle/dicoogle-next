package org.dicoogle.app.config;

import java.util.List;
import org.dicoogle.app.auth.AuthenticationService;
import org.dicoogle.app.auth.TokenAuthenticationFilter;
import org.dicoogle.app.auth.TokenService;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.crypto.factory.PasswordEncoderFactories;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.HttpStatusEntryPoint;
import org.springframework.security.web.context.SecurityContextHolderFilter;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.CorsConfigurationSource;
import org.springframework.web.cors.UrlBasedCorsConfigurationSource;

@Configuration
@EnableConfigurationProperties(SecurityProperties.class)
public class SecurityConfig {

  private static final String[] DOCS_ENDPOINTS = {
    "/v3/api-docs/**", "/v3/api-docs.yaml", "/swagger-ui.html", "/swagger-ui/**"
  };

  @Bean
  SecurityFilterChain securityFilterChain(
      HttpSecurity http, SecurityProperties properties, TokenAuthenticationFilter tokenAuthFilter)
      throws Exception {
    http.csrf(AbstractHttpConfigurer::disable)
        .cors(Customizer.withDefaults())
        .anonymous(AbstractHttpConfigurer::disable)
        .logout(AbstractHttpConfigurer::disable)
        .exceptionHandling(
            e -> e.authenticationEntryPoint(new HttpStatusEntryPoint(HttpStatus.UNAUTHORIZED)))
        .addFilterAfter(tokenAuthFilter, SecurityContextHolderFilter.class)
        .authorizeHttpRequests(
            requests -> {
              requests
                  .requestMatchers(HttpMethod.GET, "/indexer")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/ext/version")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/dic2png")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/system/ping")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/login")
                  .permitAll()
                  .requestMatchers(HttpMethod.POST, "/login")
                  .permitAll()
                  .requestMatchers(HttpMethod.GET, "/auth/methods")
                  .permitAll()
                  .requestMatchers(HttpMethod.POST, "/logout")
                  .authenticated()
                  .requestMatchers(HttpMethod.GET, "/system/index/status")
                  .authenticated()
                  .requestMatchers(HttpMethod.POST, "/system/index/index")
                  .authenticated()
                  .requestMatchers(HttpMethod.POST, "/system/index/unindex")
                  .authenticated()
                  .requestMatchers(HttpMethod.GET, "/index/task")
                  .authenticated()
                  .requestMatchers(HttpMethod.POST, "/index/task")
                  .authenticated()
                  .requestMatchers(HttpMethod.GET, "/system/config/dimse/transfer-capabilities")
                  .authenticated()
                  .requestMatchers(HttpMethod.PUT, "/system/config/dimse/transfer-capabilities/**")
                  .authenticated()
                  .requestMatchers(
                      HttpMethod.DELETE, "/system/config/dimse/transfer-capabilities/**")
                  .authenticated()
                  .requestMatchers(
                      HttpMethod.POST, "/system/config/dimse/transfer-capabilities/replace")
                  .authenticated()
                  .requestMatchers(HttpMethod.GET, "/actuator/health", "/actuator/info")
                  .permitAll();
              requests.requestMatchers(HttpMethod.GET, "/dicom-web/**").authenticated();
              requests.requestMatchers(HttpMethod.GET, "/user").hasRole("ADMIN");
              requests.requestMatchers(HttpMethod.POST, "/user").hasRole("ADMIN");
              requests.requestMatchers(HttpMethod.DELETE, "/user/**").hasRole("ADMIN");
              if (properties.isDocsEnabled()) {
                requests.requestMatchers(DOCS_ENDPOINTS).permitAll();
              }
              requests.anyRequest().authenticated();
            });

    return http.build();
  }

  @Bean
  TokenAuthenticationFilter tokenAuthenticationFilter(
      TokenService tokenService,
      AuthenticationService authenticationService,
      SecurityProperties properties) {
    return new TokenAuthenticationFilter(
        tokenService, authenticationService, properties.isBasicAuthEnabled());
  }

  @Bean
  CorsConfigurationSource corsConfigurationSource(SecurityProperties properties) {
    var configuration = new CorsConfiguration();
    var origins = properties.getAllowedOrigins();
    if (origins == null || origins.isEmpty()) {
      configuration.addAllowedOriginPattern("*");
    } else {
      configuration.setAllowedOrigins(origins);
    }
    configuration.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
    configuration.setAllowedHeaders(List.of("*"));
    configuration.setAllowCredentials(true);

    var source = new UrlBasedCorsConfigurationSource();
    source.registerCorsConfiguration("/**", configuration);
    return source;
  }

  @Bean
  PasswordEncoder passwordEncoder() {
    return PasswordEncoderFactories.createDelegatingPasswordEncoder();
  }
}

package io.github.vtallahq.rebase.scheduler.security;

import static java.nio.charset.StandardCharsets.UTF_8;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

/** Auditors read, operators read and write. Imported by the migrator so both services agree. */
@Configuration
public class SecurityConfiguration {
  static final String ISSUER = "rebase";

  @Bean
  SecurityFilterChain api(HttpSecurity http) throws Exception {
    JwtGrantedAuthoritiesConverter roles = new JwtGrantedAuthoritiesConverter();
    roles.setAuthoritiesClaimName("roles");
    roles.setAuthorityPrefix("ROLE_");
    JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
    converter.setJwtGrantedAuthoritiesConverter(roles);

    return http.csrf(csrf -> csrf.disable()) // bearer tokens only, no cookies
        .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
        .authorizeHttpRequests(
            a ->
                a.requestMatchers("/actuator/health/**", "/actuator/prometheus")
                    .permitAll()
                    // Exists only under the dev profile; elsewhere this is a 404.
                    .requestMatchers(HttpMethod.POST, "/api/v1/dev/token")
                    .permitAll()
                    // GraphQL is POST but has no mutations.
                    .requestMatchers(HttpMethod.POST, "/graphql")
                    .hasAnyRole("operator", "auditor")
                    .requestMatchers(HttpMethod.GET)
                    .hasAnyRole("operator", "auditor")
                    .anyRequest()
                    .hasRole("operator"))
        .oauth2ResourceServer(o -> o.jwt(jwt -> jwt.jwtAuthenticationConverter(converter)))
        .build();
  }

  @Bean
  JwtDecoder jwtDecoder(@Value("${rebase.jwt-secret}") String secret) {
    NimbusJwtDecoder decoder =
        NimbusJwtDecoder.withSecretKey(key(secret)).macAlgorithm(MacAlgorithm.HS256).build();
    decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(ISSUER));
    return decoder;
  }

  static SecretKey key(String secret) {
    if (secret.getBytes(UTF_8).length < 32) {
      throw new IllegalStateException("REBASE_JWT_SECRET must be at least 32 bytes");
    }
    return new SecretKeySpec(secret.getBytes(UTF_8), "HmacSHA256");
  }
}

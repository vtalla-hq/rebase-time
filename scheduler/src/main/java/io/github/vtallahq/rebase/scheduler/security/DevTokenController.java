package io.github.vtallahq.rebase.scheduler.security;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Hands out tokens to anyone who asks. For a laptop only: never enable the dev profile in public.
 */
@RestController
@Profile("dev")
class DevTokenController {
  record TokenRequest(
      @NotBlank String subject, @NotNull @Pattern(regexp = "operator|auditor") String role) {}

  record TokenResponse(String accessToken, String tokenType, long expiresIn) {}

  private static final Duration LIFETIME = Duration.ofHours(8);

  private final JwtEncoder encoder;

  DevTokenController(@Value("${rebase.jwt-secret}") String secret) {
    this.encoder = new NimbusJwtEncoder(new ImmutableSecret<>(SecurityConfiguration.key(secret)));
  }

  @PostMapping("/api/v1/dev/token")
  TokenResponse token(@Valid @RequestBody TokenRequest body) {
    // The real clock, not rebase.clock-offset: token validation uses the real clock too.
    Instant now = Instant.now();
    JwtClaimsSet claims =
        JwtClaimsSet.builder()
            .issuer(SecurityConfiguration.ISSUER)
            .subject(body.subject())
            .issuedAt(now)
            .expiresAt(now.plus(LIFETIME))
            .claim("roles", List.of(body.role()))
            .build();
    String token =
        encoder
            .encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
            .getTokenValue();
    return new TokenResponse(token, "Bearer", LIFETIME.toSeconds());
  }
}

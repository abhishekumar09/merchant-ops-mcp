package io.github.abhishekumar09.merchantops;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import javax.crypto.spec.SecretKeySpec;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

/**
 * Local development only: prints ready-to-use tokens at startup with the "dev" profile.
 * In production, tokens come from a real OAuth 2.0 authorization server.
 */
@Configuration
@Profile("dev")
class DevTokens {

    private static final Logger log = LoggerFactory.getLogger(DevTokens.class);

    static String mint(String secret, String issuer, String audience, String merchantId, String scopes) {
        var key = new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        var encoder = new NimbusJwtEncoder(new ImmutableSecret<>(key));
        Instant now = Instant.now();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(issuer)
                .audience(java.util.List.of(audience))
                .subject("dev-agent")
                .issuedAt(now)
                .expiresAt(now.plus(Duration.ofHours(8)))
                .claim("merchant_id", merchantId)
                .claim("scope", scopes)
                .build();
        return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
                .getTokenValue();
    }

    @Bean
    ApplicationRunner printDevTokens(@Value("${merchant-ops.jwt.secret}") String secret,
                                     @Value("${merchant-ops.jwt.issuer}") String issuer,
                                     @Value("${merchant-ops.jwt.audience}") String audience) {
        return args -> {
            log.info("DEV read+refund token for M-PINE-01:\n{}",
                    mint(secret, issuer, audience, "M-PINE-01", "mcp:read mcp:refund"));
            log.info("DEV read-only token for M-CAFE-02:\n{}",
                    mint(secret, issuer, audience, "M-CAFE-02", "mcp:read"));
        };
    }
}

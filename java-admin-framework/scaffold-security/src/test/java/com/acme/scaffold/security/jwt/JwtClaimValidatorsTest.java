package com.acme.scaffold.security.jwt;

import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

import java.time.Instant;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtClaimValidatorsTest {

    private static final String ISSUER = "java-admin-framework";
    private static final String AUDIENCE = "admin-api";

    private static Jwt token(String issuer, String audience, Instant exp) {
        Jwt.Builder builder = Jwt.withTokenValue("t")
                .header("alg", "HS256")
                .expiresAt(exp)
                .claim("sub", "1");
        if (issuer != null) {
            builder.issuer(issuer);
        }
        if (audience != null) {
            builder.audience(List.of(audience));
        }
        return builder.build();
    }

    @Test
    void shouldAcceptMatchingIssuerAndAudience() {
        OAuth2TokenValidator<Jwt> validator = JwtClaimValidators.issuerAndAudience(ISSUER, AUDIENCE);
        assertFalse(validator.validate(token(ISSUER, AUDIENCE, Instant.now().plusSeconds(60))).hasErrors());
    }

    @Test
    void shouldRejectWrongIssuerOrAudience() {
        OAuth2TokenValidator<Jwt> validator = JwtClaimValidators.issuerAndAudience(ISSUER, AUDIENCE);
        OAuth2TokenValidatorResult wrongIssuer =
                validator.validate(token("other-service", AUDIENCE, Instant.now().plusSeconds(60)));
        assertEquals(1, wrongIssuer.getErrors().size());

        OAuth2TokenValidatorResult wrongAudience =
                validator.validate(token(ISSUER, "other-api", Instant.now().plusSeconds(60)));
        assertEquals(1, wrongAudience.getErrors().size());

        OAuth2TokenValidatorResult missingAudience =
                validator.validate(token(ISSUER, null, Instant.now().plusSeconds(60)));
        assertEquals(1, missingAudience.getErrors().size());
    }

    @Test
    void shouldAcceptStringAudienceClaimAndRejectExpiredToken() {
        OAuth2TokenValidator<Jwt> validator = JwtClaimValidators.issuerAndAudience(ISSUER, AUDIENCE);
        Jwt stringAud = Jwt.withTokenValue("t")
                .header("alg", "HS256")
                .issuer(ISSUER)
                .claim("aud", AUDIENCE)
                .expiresAt(Instant.now().plusSeconds(60))
                .build();
        assertFalse(validator.validate(stringAud).hasErrors());

        // JwtTimestampValidator 默认允许 60s 时钟偏移，需超出容差才能稳定判定过期
        assertTrue(validator.validate(token(ISSUER, AUDIENCE, Instant.now().minusSeconds(300))).hasErrors());
    }
}

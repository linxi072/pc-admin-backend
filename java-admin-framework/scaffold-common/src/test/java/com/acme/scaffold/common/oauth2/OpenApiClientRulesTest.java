package com.acme.scaffold.common.oauth2;

import java.util.Set;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** OAuth2 redirect_uri 主机混淆与非层次 URI 绕过回归。 */
class OpenApiClientRulesTest {

    @Test
    void rejectsUserInfoHostConfusionAndOpaqueSchemes() {
        assertFalse(OpenApiClientRules.isValidRedirectUri("http://127.0.0.1:8080@evil.com/cb"));
        assertFalse(OpenApiClientRules.isValidRedirectUri("https://good.com@evil.com/cb"));
        assertFalse(OpenApiClientRules.isValidRedirectUri("javascript:alert(1)"));
        assertFalse(OpenApiClientRules.isValidRedirectUri("https://good.com/cb#frag"));
        assertFalse(OpenApiClientRules.isValidRedirectUri("http://evil.com/cb"));
        assertFalse(OpenApiClientRules.isValidRedirectUri("https:///cb"));
    }

    @Test
    void acceptsLegitimateHttpsAndLoopbackHttp() {
        assertTrue(OpenApiClientRules.isValidRedirectUri("https://client.example.com/cb?a=1"));
        assertTrue(OpenApiClientRules.isValidRedirectUri("http://localhost:8080/cb"));
        assertTrue(OpenApiClientRules.isValidRedirectUri("http://127.0.0.1:9000/cb"));
        assertTrue(OpenApiClientRules.isValidRedirectUri("http://[::1]:8080/cb"));
    }

    @Test
    void legacyEmptyWhitelistStillRejectsMaliciousUri() {
        assertFalse(OpenApiClientRules.isRedirectUriAllowed(Set.of(), "javascript:alert(1)"));
        assertFalse(OpenApiClientRules.isRedirectUriAllowed(Set.of(), "http://127.0.0.1:8080@evil.com/cb"));
        assertTrue(OpenApiClientRules.isRedirectUriAllowed(Set.of(), "https://client.example.com/cb"));
        assertFalse(OpenApiClientRules.isRedirectUriAllowed(Set.of("https://a.com/cb"), "https://b.com/cb"));
        assertTrue(OpenApiClientRules.isRedirectUriAllowed(Set.of("https://a.com/cb"), "https://a.com/cb"));
    }
}

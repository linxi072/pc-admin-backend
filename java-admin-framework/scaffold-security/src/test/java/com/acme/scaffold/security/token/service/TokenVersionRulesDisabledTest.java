package com.acme.scaffold.security.token.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.security.token.rules.TokenVersionRules;
import org.junit.jupiter.api.Test;

/** 禁用用户同步阻断凭证的纯规则回归（不依赖数据库与 Spring 容器）。 */
class TokenVersionRulesDisabledTest {

    @Test
    void disabledStatusMapsToSentinelAndInvalidatesAnyClaim() {
        Integer resolved = TokenVersionRules.resolveVersion(1, "DISABLED");
        assertEquals(TokenVersionRules.DISABLED_VERSION, resolved);
        assertFalse(TokenVersionRules.isValid(1, resolved));
        assertFalse(TokenVersionRules.isValid(Integer.MAX_VALUE, resolved));
    }

    @Test
    void activeStatusKeepsVersionAndSemanticsUnchanged() {
        assertEquals(3, TokenVersionRules.resolveVersion(3, "ACTIVE"));
        assertTrue(TokenVersionRules.isValid(3, 3));
        assertTrue(TokenVersionRules.isValid(4, 3));
        assertFalse(TokenVersionRules.isValid(2, 3));
    }

    @Test
    void missingUserOrVersionRemainsInvalid() {
        assertNull(TokenVersionRules.resolveVersion(null, "ACTIVE"));
        assertFalse(TokenVersionRules.isValid(1, null));
    }

    @Test
    void sentinelSurvivesCacheRoundTrip() {
        TokenVersionCache cache = new TokenVersionCache(30_000L);
        long generation = cache.generation();
        int disabled = TokenVersionRules.resolveVersion(2, "DISABLED");
        assertTrue(cache.putIfGeneration(9L, disabled, generation));
        assertFalse(TokenVersionRules.isValid(2, cache.get(9L)));
    }
}

package com.acme.scaffold.security.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anySet;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.acme.scaffold.security.oauth2.OAuth2AuthorizationCodeService.CodeContext;
import com.acme.scaffold.security.oauth2.domain.ConsentRequest;
import io.jsonwebtoken.Jwts;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateKey;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;

/**
 * OAuth2 用户同意端点（POST /oauth2/consent）回归测试：consent_token 签名校验、
 * 跨用户防护、deny 决策、「记住授权」落库口径与授权码签发绑定。
 */
class OAuth2ConsentEndpointTest {

    private static final String CLIENT_ID = "client-1";
    private static final String REDIRECT = "https://admin.example.com/cb";
    private static final String VALID_CHALLENGE = "a".repeat(43);

    private OAuth2AuthorizationCodeService codeService;
    private OAuth2ConsentService consentService;
    private OAuth2ConsentEndpoint endpoint;
    private RsaKeyProvider keys;
    private RSAPrivateKey foreignKey;

    @BeforeEach
    void setUp() throws Exception {
        codeService = mock(OAuth2AuthorizationCodeService.class);
        consentService = mock(OAuth2ConsentService.class);
        keys = new RsaKeyProvider(new JwtProperties());
        endpoint = new OAuth2ConsentEndpoint(codeService, consentService, keys);
        KeyPairGenerator gen = KeyPairGenerator.getInstance("RSA");
        gen.initialize(2048);
        foreignKey = (RSAPrivateKey) gen.generateKeyPair().getPrivate();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void invalidConsentTokenShouldReturn400InvalidGrant() {
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest("not-a-jwt", "allow", null));

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_grant");
        verifyNoDecision();
    }

    @Test
    void tokenSignedByForeignKeyShouldReturn400InvalidGrant() {
        String tampered = signWith(foreignKey, 42L, "st-1");
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(tampered, "allow", null));

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_grant");
        verifyNoDecision();
    }

    @Test
    void unauthenticatedPrincipalShouldReturn401LoginRequired() {
        String token = signWith(keys.getPrivateKey(), 42L, null);
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "allow", null));

        assertError(resp, HttpStatus.UNAUTHORIZED, "login_required");
        verifyNoDecision();
    }

    @Test
    void subjectMismatchShouldRejectCrossUserAuthorization() {
        loginAs(43L, "bob");
        String token = signWith(keys.getPrivateKey(), 42L, null);
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "allow", null));

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_grant");
        verifyNoDecision();
    }

    @Test
    void denyDecisionShouldReturnAccessDeniedWithoutIssuingCode() {
        loginAs(42L, "alice");
        String token = signWith(keys.getPrivateKey(), 42L, null);
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "deny", null));

        assertError(resp, HttpStatus.BAD_REQUEST, "access_denied");
        verifyNoDecision();
    }

    @Test
    void allowWithDefaultRememberShouldPersistConsentAndIssueCode() {
        loginAs(42L, "alice");
        String token = signWith(keys.getPrivateKey(), 42L, "st-3");
        when(codeService.issue(eq(CLIENT_ID), eq(REDIRECT), any())).thenReturn("auth-code-1");

        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "allow", null));

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, resp.getHeaders().getContentType());
        assertEquals("auth-code-1", resp.getBody().get("code"));
        assertEquals("st-3", resp.getBody().get("state"));

        // remember 缺省视为 true：须落库（经 service 层）且 scope 归一
        verify(consentService).record(eq(42L), eq(CLIENT_ID), eq(Set.of("read")), eq(true));

        ArgumentCaptor<CodeContext> captor = ArgumentCaptor.forClass(CodeContext.class);
        verify(codeService).issue(eq(CLIENT_ID), eq(REDIRECT), captor.capture());
        CodeContext ctx = captor.getValue();
        assertEquals(42L, ctx.userId());
        assertEquals("alice", ctx.username());
        assertEquals(CLIENT_ID, ctx.clientId());
        assertEquals("read", ctx.scope());
        assertEquals(REDIRECT, ctx.redirectUri());
        assertEquals(VALID_CHALLENGE, ctx.codeChallenge());
        assertEquals("S256", ctx.codeChallengeMethod());
        assertEquals(7L, ctx.tenantId());
    }

    @Test
    void allowWithoutRememberShouldIssueCodeButNotPersist() {
        loginAs(42L, "alice");
        String token = signWith(keys.getPrivateKey(), 42L, null);
        when(codeService.issue(eq(CLIENT_ID), eq(REDIRECT), any())).thenReturn("auth-code-2");

        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "allow", false));

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals("auth-code-2", resp.getBody().get("code"));
        // state 为空串时不再回传
        org.junit.jupiter.api.Assertions.assertFalse(resp.getBody().containsKey("state"));
        // 端点始终调用 consentService.record；remember=false 由 service 内部跳过落库
        verify(consentService).record(eq(42L), eq(CLIENT_ID), eq(Set.of("read")), eq(false));
        verify(codeService).issue(eq(CLIENT_ID), eq(REDIRECT), any());
    }

    @Test
    void scopeInTokenShouldBeParsedIntoMultipleScopesForPersistence() {
        loginAs(42L, "alice");
        String token = signWithScope(keys.getPrivateKey(), 42L, "read,profile");
        ResponseEntity<Map<String, Object>> resp =
                endpoint.consent(new ConsentRequest(token, "allow", true));

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        verify(consentService).record(eq(42L), eq(CLIENT_ID), eq(Set.of("read", "profile")), eq(true));
    }

    private static void loginAs(Long userId, String username) {
        CurrentPrincipal principal = new CurrentPrincipal(userId, username, username, 7L,
                "admin-web", 1, Set.of("USER"), Set.of("system:user:list"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private void verifyNoDecision() {
        verify(consentService, never()).record(any(), anyString(), anySet(),
                org.mockito.ArgumentMatchers.anyBoolean());
        verify(codeService, never()).issue(anyString(), anyString(), any());
    }

    private String signWith(RSAPrivateKey key, Long userId, String state) {
        return Jwts.builder()
                .setHeaderParam("kid", keys.getKeyId())
                .subject(String.valueOf(userId))
                .claim("client_id", CLIENT_ID)
                .claim("scope", "read")
                .claim("redirect_uri", REDIRECT)
                .claim("state", state == null ? "" : state)
                .claim("code_challenge", VALID_CHALLENGE)
                .claim("code_challenge_method", "S256")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 300_000))
                .signWith(key, Jwts.SIG.RS256)
                .compact();
    }

    private String signWithScope(RSAPrivateKey key, Long userId, String scope) {
        return Jwts.builder()
                .setHeaderParam("kid", keys.getKeyId())
                .subject(String.valueOf(userId))
                .claim("client_id", CLIENT_ID)
                .claim("scope", scope)
                .claim("redirect_uri", REDIRECT)
                .claim("state", "")
                .claim("code_challenge", "")
                .claim("code_challenge_method", "")
                .issuedAt(new Date())
                .expiration(new Date(System.currentTimeMillis() + 300_000))
                .signWith(key, Jwts.SIG.RS256)
                .compact();
    }

    private static void assertError(ResponseEntity<Map<String, Object>> resp,
                                    HttpStatus status, String code) {
        assertEquals(status, resp.getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, resp.getHeaders().getContentType());
        assertEquals(code, resp.getBody().get("error"));
        assertTrue(resp.getBody().containsKey("error_description"));
    }
}

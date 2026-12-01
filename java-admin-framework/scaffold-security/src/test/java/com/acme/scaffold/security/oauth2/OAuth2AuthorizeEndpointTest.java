package com.acme.scaffold.security.oauth2;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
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
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.acme.scaffold.security.oauth2.OAuth2AuthorizationCodeService.CodeContext;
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
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

/**
 * OAuth2 授权端点（GET /oauth2/authorize）回归测试：协议参数校验顺序、
 * consent 分流（未同意 → 签发签名 consent_token；已同意 → 直接签发授权码）。
 */
class OAuth2AuthorizeEndpointTest {

    private static final String CLIENT_ID = "client-1";
    private static final String REDIRECT = "https://admin.example.com/cb";
    private static final String VALID_CHALLENGE = "a".repeat(43);

    private OAuth2ClientDataPort clientPort;
    private OAuth2AuthorizationCodeService codeService;
    private OAuth2ConsentService consentService;
    private OAuth2AuthorizeEndpoint endpoint;
    private NimbusJwtDecoder consentTokenDecoder;

    @BeforeEach
    void setUp() {
        clientPort = mock(OAuth2ClientDataPort.class);
        codeService = mock(OAuth2AuthorizationCodeService.class);
        consentService = mock(OAuth2ConsentService.class);
        RsaKeyProvider keys = new RsaKeyProvider(new JwtProperties());
        endpoint = new OAuth2AuthorizeEndpoint(clientPort, codeService, consentService, keys);
        consentTokenDecoder = NimbusJwtDecoder.withPublicKey(keys.getPublicKey()).build();
    }

    @AfterEach
    void clearSecurityContext() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void unsupportedResponseTypeShouldReturn400() {
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("token", CLIENT_ID,
                REDIRECT, "read", null, null, null);

        assertError(resp, HttpStatus.BAD_REQUEST, "unsupported_response_type");
        verifyNoDataAccess();
    }

    @Test
    void inactiveClientShouldReturn401InvalidClient() {
        when(clientPort.getActive(CLIENT_ID))
                .thenThrow(new BusinessException(CommonErrorCode.UNAUTHORIZED, "客户端无效"));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, null, null);

        assertError(resp, HttpStatus.UNAUTHORIZED, "invalid_client");
        verifyNoDataAccess();
    }

    @Test
    void pkceRequiredClientWithoutChallengeShouldReturn400() {
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), true));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, null, null);

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_request");
        verify(consentService, never()).isApproved(any(), anyString(), anySet());
    }

    @Test
    void invalidPkceMethodShouldReturn400() {
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), true));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, VALID_CHALLENGE, "MD5");

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_request");
    }

    @Test
    void scopeBeyondClientGrantShouldReturn400InvalidScope() {
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), false));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read,admin", null, null, null);

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_scope");
    }

    @Test
    void redirectUriOutsideWhitelistShouldReturn400() {
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"),
                        Set.of("https://admin.example.com/cb"), false));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                "https://evil.example.com/cb", "read", null, null, null);

        assertError(resp, HttpStatus.BAD_REQUEST, "invalid_request");
    }

    @Test
    void unauthenticatedPrincipalShouldReturn401LoginRequired() {
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), false));
        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, null, null);

        assertError(resp, HttpStatus.UNAUTHORIZED, "login_required");
        verify(consentService, never()).isApproved(any(), anyString(), anySet());
    }

    @Test
    void notApprovedConsentShouldReturnConsentRequiredWithSignedToken() {
        loginAs(42L, "alice");
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), false));
        when(consentService.isApproved(eq(42L), eq(CLIENT_ID), eq(Set.of("read")))).thenReturn(false);

        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", "st-1", null, null);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, resp.getHeaders().getContentType());
        assertEquals("consent_required", resp.getBody().get("error"));
        assertEquals(CLIENT_ID, resp.getBody().get("client_id"));
        assertEquals(Set.of("read"), resp.getBody().get("scopes"));
        assertEquals("st-1", resp.getBody().get("state"));
        verify(codeService, never()).issue(anyString(), anyString(), any());

        Jwt jwt = consentTokenDecoder.decode((String) resp.getBody().get("consent_token"));
        assertEquals("42", jwt.getSubject());
        assertEquals(CLIENT_ID, jwt.getClaimAsString("client_id"));
        assertEquals("read", jwt.getClaimAsString("scope"));
        assertEquals(REDIRECT, jwt.getClaimAsString("redirect_uri"));
        assertEquals("st-1", jwt.getClaimAsString("state"));
        assertNotNull(jwt.getExpiresAt());
    }

    @Test
    void approvedConsentShouldIssueCodeDirectly() {
        loginAs(42L, "alice");
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), false));
        when(consentService.isApproved(eq(42L), eq(CLIENT_ID), eq(Set.of("read")))).thenReturn(true);
        when(codeService.issue(eq(CLIENT_ID), eq(REDIRECT), any())).thenReturn("auth-code-1");

        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", "st-2", VALID_CHALLENGE, "S256");

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        assertEquals("auth-code-1", resp.getBody().get("code"));
        assertEquals("st-2", resp.getBody().get("state"));
        verify(consentService, never()).record(any(), anyString(), anySet(), org.mockito.ArgumentMatchers.anyBoolean());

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
    }

    @Test
    void omittedScopeShouldDefaultToClientScopes() {
        loginAs(42L, "alice");
        // LinkedHashSet 保证 scope 顺序稳定（parseScopes 的保序契约）
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID,
                        new java.util.LinkedHashSet<>(List.of("read", "write")), Set.of(), false));
        when(consentService.isApproved(eq(42L), eq(CLIENT_ID), eq(Set.of("read", "write")))).thenReturn(true);
        when(codeService.issue(eq(CLIENT_ID), eq(REDIRECT), any())).thenReturn("auth-code-2");

        ResponseEntity<Map<String, Object>> resp = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, null, null, null, null);

        assertEquals(HttpStatus.OK, resp.getStatusCode());
        ArgumentCaptor<CodeContext> captor = ArgumentCaptor.forClass(CodeContext.class);
        verify(codeService).issue(eq(CLIENT_ID), eq(REDIRECT), captor.capture());
        assertEquals("read,write", captor.getValue().scope());
    }

    @Test
    void consentTokenShouldBeUniquePerRequest() {
        loginAs(42L, "alice");
        when(clientPort.getActive(CLIENT_ID))
                .thenReturn(new OAuth2ClientView(CLIENT_ID, Set.of("read"), Set.of(), false));
        when(consentService.isApproved(any(), anyString(), anySet())).thenReturn(false);

        ResponseEntity<Map<String, Object>> first = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, null, null);
        ResponseEntity<Map<String, Object>> second = endpoint.authorize("code", CLIENT_ID,
                REDIRECT, "read", null, null, null);

        assertNotEquals(first.getBody().get("consent_token"), second.getBody().get("consent_token"));
    }

    private static void loginAs(Long userId, String username) {
        CurrentPrincipal principal = new CurrentPrincipal(userId, username, username, 7L,
                "admin-web", 1, Set.of("USER"), Set.of("system:user:list"));
        SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(principal, null, List.of()));
    }

    private void verifyNoDataAccess() {
        verify(consentService, never()).isApproved(any(), anyString(), anySet());
        verify(codeService, never()).issue(anyString(), anyString(), any());
    }

    private static void assertError(ResponseEntity<Map<String, Object>> resp,
                                    HttpStatus status, String code) {
        assertEquals(status, resp.getStatusCode());
        assertEquals(MediaType.APPLICATION_JSON, resp.getHeaders().getContentType());
        assertEquals(code, resp.getBody().get("error"));
        assertTrue(resp.getBody().containsKey("error_description"));
    }
}

package com.acme.scaffold.security.token.service;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.DynamicMapper;
import com.acme.scaffold.mybatis.dsl.DynamicStatement;
import com.acme.scaffold.common.tenant.TenantContext;
import com.acme.scaffold.common.tenant.TenantEnforcement;
import com.acme.scaffold.security.error.SecurityErrorCode;
import com.acme.scaffold.security.jwt.JwtProperties;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

/**
 * 刷新令牌服务全生命周期回归（TEST-COVERAGE-PLAN 第二批 · security 优先项）：
 * 签发（哈希落库不存明文 / UA 截断 / TTL 生效）、校验（有效 / 吊销连带家族 / 过期 / 未知令牌）、
 * 轮换（历史数据无 familyId 的兼容签发）、吊销（登出 / 会话 / 设备 / 空设备回落）、
 * 会话挤占（最早登录淘汰交由 SessionLimitRules 纯函数裁决）。
 */
class RefreshTokenServiceLifecycleTest {

    private LifeCycleMapper mapper;
    private RefreshTokenService service;

    @BeforeEach
    void setUp() {
        TenantContext.clear();
        TenantEnforcement.configure(null);
        mapper = new LifeCycleMapper();
        JwtProperties props = org.mockito.Mockito.mock(JwtProperties.class);
        org.mockito.Mockito.when(props.getRefreshTokenTtl()).thenReturn(Duration.ofDays(7));
        service = new RefreshTokenService(new DSLContext(mapper), props);
    }

    @AfterEach
    void tearDown() {
        TenantContext.clear();
        TenantEnforcement.configure(null);
    }

    // ------------------------------------------------------------------
    // 签发
    // ------------------------------------------------------------------

    @Test
    void issueShouldPersistHashNotRawTokenAndTruncateUserAgent() {
        String raw = service.issue(42L, "web", "device-1", "a".repeat(600), "203.0.113.10");

        // 原始令牌 32 字节 hex（64 字符），且明文绝不进入落库语句绑定
        assertEquals(64, raw.length());
        assertTrue(raw.matches("[0-9a-f]{64}"), "签发令牌应为小写 hex");
        assertFalse(mapper.lastInsertBinds.contains(raw), "原始令牌不得落库");

        // 落库的是 SHA-256(raw) hex，UA 截断到 500
        assertTrue(mapper.lastInsertBinds.contains(sha256Hex(raw)), "落库值应为 SHA-256 哈希");
        assertTrue(mapper.lastInsertBinds.contains("a".repeat(500)), "UA 应截断至 500 字符");
        assertEquals(1, mapper.inserts.get());
    }

    @Test
    void issueShouldApplyConfiguredRefreshTtl() {
        service.issue(42L, "web", null, null, null);

        Timestamp expires = mapper.lastInsertBinds.stream()
                .filter(Timestamp.class::isInstance)
                .map(Timestamp.class::cast)
                .max(Timestamp::compareTo)
                .orElseThrow();
        // expiresAt ≈ now + 7d（允许秒级时钟漂移）
        long deltaMs = expires.getTime() - (System.currentTimeMillis() + Duration.ofDays(7).toMillis());
        assertTrue(Math.abs(deltaMs) < 60_000, "过期时间应等于签发时刻 + 配置 TTL，偏差 " + deltaMs + "ms");
    }

    // ------------------------------------------------------------------
    // 校验
    // ------------------------------------------------------------------

    @Test
    void verifyValidTokenShouldReturnUserIdAndTouchLastUsed() {
        Long userId = service.verify("raw-token");

        assertEquals(42L, userId);
        assertEquals(1, mapper.touchUpdates.get(), "有效校验应刷新 last_used_at");
        assertEquals(0, mapper.familyRevokes.get());
    }

    @Test
    void verifyRevokedTokenShouldRevokeFamilyAndThrow() {
        mapper.row.put("revoked_at", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.verify("raw-token"));

        assertEquals(SecurityErrorCode.TOKEN_REVOKED.code(), ex.getErrorCode().code());
        assertEquals(1, mapper.familyRevokes.get(), "重放检测应连带吊销整个家族");
    }

    @Test
    void verifyExpiredTokenShouldThrowRefreshInvalidWithoutFamilyRevoke() {
        mapper.row.put("expires_at", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.verify("raw-token"));

        assertEquals(SecurityErrorCode.REFRESH_INVALID.code(), ex.getErrorCode().code());
        assertEquals(0, mapper.familyRevokes.get(), "过期 ≠ 重放，不应连带吊销家族");
    }

    @Test
    void verifyUnknownTokenShouldThrowRefreshInvalid() {
        mapper.unknownToken = true;

        BusinessException ex = assertThrows(BusinessException.class, () -> service.verify("no-such-token"));

        assertEquals(SecurityErrorCode.REFRESH_INVALID.code(), ex.getErrorCode().code());
    }

    // ------------------------------------------------------------------
    // 轮换
    // ------------------------------------------------------------------

    @Test
    void rotateLegacyRowWithoutFamilyShouldClaimAndIssue() {
        // 历史数据 family_id 为空：轮换应先原子占用，再以回落的新家族签发（不抛异常）
        mapper.row.put("family_id", null);

        String newToken = service.rotate("raw-token");

        assertNotNull(newToken);
        assertEquals(1, mapper.claimCalls.get());
        assertEquals(1, mapper.inserts.get());
        assertEquals(0, mapper.familyRevokes.get());
    }

    @Test
    void rotateExpiredTokenShouldThrowRefreshInvalidWithoutClaim() {
        mapper.row.put("expires_at", Timestamp.valueOf(LocalDateTime.now().minusMinutes(1)));

        BusinessException ex = assertThrows(BusinessException.class, () -> service.rotate("raw-token"));

        assertEquals(SecurityErrorCode.REFRESH_INVALID.code(), ex.getErrorCode().code());
        assertEquals(0, mapper.claimCalls.get());
        assertEquals(0, mapper.inserts.get());
    }

    // ------------------------------------------------------------------
    // 吊销
    // ------------------------------------------------------------------

    @Test
    void revokeByUserShouldMarkLogoutForAllActiveRows() {
        service.revokeByUser(42L);

        assertTrue(mapper.lastUpdateBinds.contains("LOGOUT"));
        assertEquals(0, mapper.familyRevokes.get());
    }

    @Test
    void revokeBySessionShouldReturnAffectedRows() {
        mapper.updateRows = 1;

        int rows = service.revokeBySession(42L, "session-1");

        assertEquals(1, rows);
        assertTrue(mapper.lastUpdateBinds.contains("DEVICE_REVOKED"));
        assertTrue(mapper.lastUpdateBinds.contains("session-1"));
    }

    @Test
    void revokeByUserAndClientShouldBeDeviceRevoked() {
        mapper.updateRows = 2;

        int rows = service.revokeByUserAndClient(42L, "web");

        assertEquals(2, rows);
        assertTrue(mapper.lastUpdateBinds.contains("DEVICE_REVOKED"));
        assertTrue(mapper.lastUpdateBinds.contains("web"));
    }

    @Test
    void revokeByUserAndDeviceWithBlankDeviceShouldFallBackToLogoutAndReturnMinusOne() {
        int rows = service.revokeByUserAndDevice(42L, "  ");

        assertEquals(-1, rows, "无设备标识退化为按用户全量吊销");
        assertTrue(mapper.lastUpdateBinds.contains("LOGOUT"));
        assertFalse(mapper.lastUpdateBinds.contains("DEVICE_REVOKED"));
    }

    // ------------------------------------------------------------------
    // 会话挤占（最早登录淘汰，纯函数裁决）
    // ------------------------------------------------------------------

    @Test
    void revokeOldestSessionsShouldEvictEarliestIssuedSessions() {
        // 三个活跃会话，id=1 登录最早：保留 2 个 → 淘汰 id=1
        mapper.sessionRows = List.of(
                sessionRow(1L, "2026-11-01T10:00:00", "2026-11-30T10:00:00"),
                sessionRow(2L, "2026-11-20T10:00:00", "2026-11-30T10:00:00"),
                sessionRow(3L, "2026-11-25T10:00:00", "2026-11-30T10:00:00"));

        service.revokeOldestSessions(42L, 2);

        assertTrue(mapper.lastUpdateBinds.contains("SESSION_LIMIT"));
        assertTrue(mapper.lastUpdateBinds.contains(1L), "最早登录的会话应被淘汰");
        assertFalse(mapper.lastUpdateBinds.contains(2L), "较晚登录的会话应保留");
        assertFalse(mapper.lastUpdateBinds.contains(3L), "较晚登录的会话应保留");
    }

    @Test
    void revokeOldestSessionsWithNonPositiveKeepShouldEvictAllActive() {
        mapper.sessionRows = List.of(
                sessionRow(1L, "2026-11-01T10:00:00", "2026-11-30T10:00:00"),
                sessionRow(2L, "2026-11-20T10:00:00", "2026-11-30T10:00:00"));

        service.revokeOldestSessions(42L, -1);

        assertTrue(mapper.lastUpdateBinds.contains("SESSION_LIMIT"));
        assertTrue(mapper.lastUpdateBinds.contains(1L));
        assertTrue(mapper.lastUpdateBinds.contains(2L));
    }

    // ------------------------------------------------------------------
    // 假持久层：按绑定值特征路由语句语义
    // ------------------------------------------------------------------

    private static Map<String, Object> sessionRow(long id, String issuedAt, String lastUsedAt) {
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", id);
        row.put("issued_at", Timestamp.valueOf(LocalDateTime.parse(issuedAt)));
        row.put("last_used_at", Timestamp.valueOf(LocalDateTime.parse(lastUsedAt)));
        return row;
    }

    private static String sha256Hex(String raw) {
        try {
            MessageDigest md = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(md.digest(raw.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static final class LifeCycleMapper implements DynamicMapper {

        final Map<String, Object> row = tokenRow();
        final AtomicInteger inserts = new AtomicInteger();
        final AtomicInteger claimCalls = new AtomicInteger();
        final AtomicInteger familyRevokes = new AtomicInteger();
        final AtomicInteger touchUpdates = new AtomicInteger();
        List<Object> lastInsertBinds = List.of();
        List<Object> lastUpdateBinds = List.of();
        List<Map<String, Object>> sessionRows = List.of();
        boolean unknownToken = false;
        int updateRows = 0;

        @Override
        public List<Map<String, Object>> select(DynamicStatement statement) {
            // fetchOne（findByRaw）与列投影（revokeOldestSessions）都经 select 通道：
            // 未知令牌返回空集；会话行非空时返回会话投影行，否则返回令牌单行
            if (unknownToken) {
                return List.of();
            }
            return sessionRows.isEmpty() ? List.of(new LinkedHashMap<>(row)) : sessionRows;
        }

        @Override
        public Map<String, Object> selectOne(DynamicStatement statement) {
            return unknownToken ? null : new LinkedHashMap<>(row);
        }

        @Override
        public int update(DynamicStatement statement) {
            List<Object> binds = statement.getBinds();
            lastUpdateBinds = List.copyOf(binds);
            if (binds.contains("REUSE_DETECTED")) {
                familyRevokes.incrementAndGet();
                return 1;
            }
            if (binds.contains("ROTATED")) {
                claimCalls.incrementAndGet();
                row.put("revoked_at", Timestamp.valueOf(LocalDateTime.now()));
                return 1;
            }
            if (binds.contains("LOGOUT") || binds.contains("DEVICE_REVOKED")
                    || binds.contains("SESSION_LIMIT")) {
                return updateRows;
            }
            touchUpdates.incrementAndGet();
            return 1;
        }

        @Override
        public int insert(DynamicStatement statement) {
            lastInsertBinds = List.copyOf(statement.getBinds());
            inserts.incrementAndGet();
            return 1;
        }

        @Override
        public int delete(DynamicStatement statement) {
            return 0;
        }
    }

    private static Map<String, Object> tokenRow() {
        LocalDateTime now = LocalDateTime.now();
        Map<String, Object> row = new LinkedHashMap<>();
        row.put("id", 100L);
        row.put("tenant_id", 0L);
        row.put("user_id", 42L);
        row.put("client_id", "web");
        row.put("session_id", "session-1");
        row.put("family_id", "family-1");
        row.put("token_hash", "hash");
        row.put("device_id", "device-1");
        row.put("user_agent", "ua");
        row.put("ip_address", "203.0.113.10");
        row.put("issued_at", Timestamp.valueOf(now.minusMinutes(1)));
        row.put("expires_at", Timestamp.valueOf(now.plusDays(1)));
        row.put("revoked_at", null);
        row.put("revoke_reason", null);
        row.put("reuse_detected", 0);
        return row;
    }
}

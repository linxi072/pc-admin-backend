package com.acme.scaffold.system.online.service;

import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.common.text.TextUtils;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Field;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.acme.scaffold.security.permission.DataScope;
import com.acme.scaffold.security.permission.DataScopeConditions;
import com.acme.scaffold.security.token.port.OnlineSessionReleasePort;
import com.acme.scaffold.security.token.service.RefreshTokenService;
import com.acme.scaffold.security.token.service.TokenVersionService;
import com.acme.scaffold.system.online.domain.model.SysLoginRestriction;
import com.acme.scaffold.system.online.domain.model.SysOnlineSession;
import com.acme.scaffold.system.online.domain.rule.OnlineSessionRules;
import com.acme.scaffold.system.online.domain.LoginRestrictionView;
import com.acme.scaffold.system.online.domain.OnlineUserQuery;
import com.acme.scaffold.system.online.domain.OnlineUserView;
import com.acme.scaffold.system.online.domain.RestrictLoginRequest;
import com.acme.scaffold.system.user.domain.model.SysUser;
import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;

import java.util.Map;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 在线用户管理服务（V27，C2 重构：登录限制子域已抽离至 {@link LoginRestrictionService}）。
 *
 * <p><b>数据模型</b>：一行 {@code sys_online_session} = 一个在线设备会话，
 * 业务键 {@code (tenant_id, user_id, device_id)}（device_id 即前端 X-Device-Id 头）。
 * 登录登记 → 请求心跳保活 → 登出/强制下线/限制连带下线置 {@code OFFLINE}。</p>
 *
 * <p><b>限制登录语义</b>：写入 {@code sys_login_restriction}（限时+原因），登录链路
 * {@code AuthService} 强制校验；限制生效时同步强制下线其全部在线会话。该逻辑现由
 * {@link LoginRestrictionService} 承载，本类仅做委托，公开方法签名不变。</p>
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class OnlineUserService implements OnlineSessionReleasePort {
    private static final String RESOURCE_CODE = "system:online";
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    /** 下线原因（sys_online_session.offline_reason）。 */
    public static final String REASON_LOGOUT = "LOGOUT";
    public static final String REASON_FORCE_LOGOUT = "FORCE_LOGOUT";
    public static final String REASON_RESTRICTED = "RESTRICTED";
    public static final String REASON_INACTIVITY = "INACTIVITY";
    public static final String REASON_PASSWORD_CHANGED = "PASSWORD_CHANGED";

    private static final SqlTables.TableRef OS = SqlTables.SYS_ONLINE_SESSION;

    private final DSLContext dsl;
    private final RefreshTokenService refreshTokenService;
    private final TokenVersionService tokenVersionService;
    private final SecurityContextFacade securityContextFacade;
    private final JwtProperties jwtProperties;
    private final LoginRestrictionService loginRestrictionService;

    // ------------------------------------------------------------------
    // 会话登记与心跳（登录链路 / OnlineSessionFilter 调用）
    // ------------------------------------------------------------------

    /**
     * 登录成功后登记在线会话（upsert）：同设备重复登录重置登录时间与会话状态。
     */
    @Transactional
    public void registerSession(Long userId, String username, String displayName, String deviceId,
                                String clientId, String ip, String userAgent) {
        LocalDateTime now = LocalDateTime.now();
        SysOnlineSession exist = SqlWriters.fetchOne(dsl, OS,
                SysOnlineSession.class,
                DSL.and(OS.field("user_id", Long.class).eq(userId),
                        deviceEq(deviceId)));
        if (exist == null) {
            SysOnlineSession row = new SysOnlineSession();
            row.setUserId(userId);
            row.setDeviceId(deviceId);
            row.setClientId(StringUtils.hasText(clientId) ? clientId : "web");
            row.setUsername(username);
            row.setDisplayName(displayName);
            row.setLoginIp(ip);
            row.setUserAgent(TextUtils.truncate(userAgent, 500));
            row.setLoginAt(now);
            row.setLastActiveAt(now);
            row.setStatus(SysOnlineSession.STATUS_ONLINE);
            SqlWriters.insert(dsl, OS, row);
        } else {
            SysOnlineSession patch = new SysOnlineSession();
            patch.setLoginIp(ip);
            patch.setUserAgent(TextUtils.truncate(userAgent, 500));
            patch.setClientId(StringUtils.hasText(clientId) ? clientId : "web");
            patch.setLoginAt(now);
            patch.setLastActiveAt(now);
            patch.setStatus(SysOnlineSession.STATUS_ONLINE);
            patch.setDisplayName(displayName);
            SqlWriters.updateByIdWithNulls(dsl, OS, exist.getId(), patch,
                    Set.of("offline_reason"));
        }
    }

    /** 心跳写库：仅更新在线行的最近活跃时间（OFFLINE 行不复活）。 */
    public void touch(Long userId, String deviceId) {
        if (userId == null || deviceId == null || deviceId.isBlank()) {
            return;
        }
        dsl.update(OS.table())
                .set(OS.field("last_active_at", Timestamp.class),
                        Timestamp.valueOf(LocalDateTime.now()))
                .where(OS.field("user_id", Long.class).eq(userId)
                        .and(OS.field("device_id", String.class).eq(deviceId))
                        .and(OS.field("status", String.class)
                                .eq(SysOnlineSession.STATUS_ONLINE)))
                .execute();
    }

    /**
     * 会话是否仍然在线（过滤器校验用）。
     *
     * @return {@code true}=在线放行；{@code false}=行存在但已下线（应 401）；
     *         {@code null}=无会话行（改造前签发的历史令牌等），调用方按 fail-open 放行
     */
    public Boolean sessionState(Long userId, String deviceId) {
        if (userId == null || deviceId == null || deviceId.isBlank()) {
            return null;
        }
        SysOnlineSession row = SqlWriters.fetchOne(dsl, OS,
                SysOnlineSession.class,
                DSL.and(OS.field("user_id", Long.class).eq(userId),
                        OS.field("device_id", String.class).eq(deviceId)));
        if (row == null) {
            return null;
        }
        return SysOnlineSession.STATUS_ONLINE.equals(row.getStatus());
    }

    /** 登出 / 改密：把该用户全部在线会话置离线。 */
    @Transactional
    public int markOfflineByUser(Long userId, String reason) {
        if (userId == null) {
            return 0;
        }
        int affected = dsl.update(OS.table())
                .set(OS.field("status", String.class), SysOnlineSession.STATUS_OFFLINE)
                .set(OS.field("offline_reason", String.class), reason)
                .where(OS.field("user_id", Long.class).eq(userId)
                        .and(OS.field("status", String.class)
                                .eq(SysOnlineSession.STATUS_ONLINE)))
                .execute();
        // 访问令牌不携带 deviceId，客户端可省略/伪造 X-Device-Id 绕过在线会话校验。
        // 递增 tokenVersion 后 TokenVersionVerifier 会在下一个请求统一失效全部旧凭证。
        tokenVersionService.bumpUsers(List.of(userId));
        return affected;
    }

    /**
     * 会话空闲回收联动（由 {@code SessionCleanupService} 周期调用）。
     *
     * @param cutoff 空闲截止时间（now - session-max-inactive）
     * @return 置离线的行数
     */
    @Transactional
    @Override
    public int releaseInactiveSessions(LocalDateTime cutoff) {
        return dsl.update(OS.table())
                .set(OS.field("status", String.class), SysOnlineSession.STATUS_OFFLINE)
                .set(OS.field("offline_reason", String.class), REASON_INACTIVITY)
                .where(OS.field("status", String.class)
                        .eq(SysOnlineSession.STATUS_ONLINE)
                        .and(OS.field("last_active_at", Timestamp.class)
                                .lessThan(Timestamp.valueOf(cutoff))))
                .execute();
    }

    // ------------------------------------------------------------------
    // 查询
    // ------------------------------------------------------------------

    /**
     * 分页查询在线会话。状态筛选口径与 {@link OnlineSessionRules#displayStatus} 一致：
     * RESTRICTED 优先于 IDLE/ONLINE。
     */
    @DataScope(resourceCode = RESOURCE_CODE, name = "在线用户管理")
    public PageResult<OnlineUserView> page(OnlineUserQuery query) {
        LocalDateTime now = LocalDateTime.now();
        String username = OnlineUserQuery.normalize(query.username());
        String ip = OnlineUserQuery.normalize(query.ip());
        String status = OnlineUserQuery.normalize(query.status());

        Set<Long> restrictedUserIds = loginRestrictionService.activeRestrictedUserIds(now);

        List<Condition> conds = new ArrayList<>();
        conds.add(OS.field("status", String.class)
                .eq(SysOnlineSession.STATUS_ONLINE));
        // 在线会话表无机构列，但有 user_id：机构范围按可见用户集合过滤，SELF 按本人会话过滤。
        conds.add(DataScopeConditions.of(OS, null, "user_id"));
        if (username != null) {
            conds.add(OS.field("username", String.class)
                    .like("%" + SqlWriters.likePattern(username) + "%", '\\'));
        }
        if (ip != null) {
            conds.add(OS.field("login_ip", String.class)
                    .like("%" + SqlWriters.likePattern(ip) + "%", '\\'));
        }
        if ("RESTRICTED".equalsIgnoreCase(status)) {
            if (restrictedUserIds.isEmpty()) {
                return PageResult.empty(query.page(), query.size());
            }
            conds.add(OS.field("user_id", Long.class).in(restrictedUserIds));
        } else if ("ONLINE".equalsIgnoreCase(status) || "IDLE".equalsIgnoreCase(status)) {
            LocalDateTime cutoff = now.minus(jwtProperties.getOnlineSessionIdleThreshold());
            boolean idle = "IDLE".equalsIgnoreCase(status);
            conds.add(idle
                    ? OS.field("last_active_at", Timestamp.class)
                    .lessThan(Timestamp.valueOf(cutoff))
                    : OS.field("last_active_at", Timestamp.class)
                    .greaterOrEqual(Timestamp.valueOf(cutoff)));
            if (!restrictedUserIds.isEmpty()) {
                conds.add(OS.field("user_id", Long.class)
                        .notIn(restrictedUserIds));
            }
        }

        var pageQuery = query.toPageQuery();
        PageResult<SysOnlineSession> page = SqlWriters.page(dsl, OS,
                SysOnlineSession.class, DSL.and(conds), pageQuery,
                OS.field("last_active_at", Timestamp.class).desc(),
                OS.field("id", Long.class).desc());

        Map<Long, String> freshNames = freshDisplayNames(page.records());
        List<OnlineUserView> views = page.records().stream()
                .map(row -> new OnlineUserView(
                        row.getId(),
                        row.getUserId(),
                        row.getUsername(),
                        freshNames.getOrDefault(row.getUserId(), row.getDisplayName()),
                        row.getLoginIp(),
                        row.getLoginAt(),
                        row.getLastActiveAt(),
                        OnlineSessionRules.displayStatus(row.getLastActiveAt(),
                                restrictedUserIds.contains(row.getUserId()),
                                jwtProperties.getOnlineSessionIdleThreshold(), now),
                        row.getDeviceId(),
                        row.getUserAgent()))
                .toList();
        return new PageResult<>(page.page(), page.size(), page.total(), views);
    }

    // ------------------------------------------------------------------
    // 写操作（登录限制子域委托 LoginRestrictionService）
    // ------------------------------------------------------------------

    /** 分页查询登录限制记录。 */
    public PageResult<LoginRestrictionView> restrictionPage(int page, int size, String username, String status) {
        return loginRestrictionService.restrictionPage(page, size, username, status);
    }

    /** 查询用户当前生效的限制（登录链路拦截用）；无则返回 null。 */
    public SysLoginRestriction findActiveRestriction(Long userId) {
        return loginRestrictionService.findActiveRestriction(userId);
    }

    /** 设置临时限制登录：写入限制记录并同步强制下线该用户全部在线会话。 */
    @DataScope(resourceCode = RESOURCE_CODE, name = "在线用户管理")
    @Transactional
    public Long restrict(Long userId, RestrictLoginRequest request) {
        assertTargetUserInScope(userId);
        return loginRestrictionService.restrict(userId, request);
    }

    /** 手动解除登录限制（幂等）。 */
    @DataScope(resourceCode = RESOURCE_CODE, name = "在线用户管理")
    @Transactional
    public int release(Long userId) {
        assertTargetUserInScope(userId);
        return loginRestrictionService.release(userId);
    }

    /** 数据权限内的目标用户才允许被限制/解除；越权与不存在统一为 NOT_FOUND。 */
    private void assertTargetUserInScope(Long userId) {
        if (userId == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "目标用户不存在");
        }
        SysUser target = SqlWriters.fetchOne(dsl, USER, SysUser.class,
                DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("id", Long.class).eq(userId),
                        DataScopeConditions.of(USER, "org_id", "id")));
        if (target == null) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "目标用户不存在");
        }
    }

    /** 到期自动解除（定时任务）。 */
    @Transactional
    public int releaseExpired() {
        return loginRestrictionService.releaseExpired();
    }

    // ------------------------------------------------------------------
    // 强制下线（本服务内聚）
    // ------------------------------------------------------------------

    /**
     * 批量强制下线：吊销目标会话对应设备的刷新令牌并置会话离线。
     */
    @DataScope(resourceCode = RESOURCE_CODE, name = "在线用户管理")
    @Transactional
    public int forceLogout(List<Long> sessionIds) {
        List<SysOnlineSession> rows = SqlWriters.fetchList(dsl, OS,
                SysOnlineSession.class,
                DSL.and(OS.field("id", Long.class).in(sessionIds),
                        OS.field("status", String.class)
                                .eq(SysOnlineSession.STATUS_ONLINE),
                        DataScopeConditions.of(OS, null, "user_id")));
        if (rows.isEmpty()) {
            throw new BusinessException(CommonErrorCode.NOT_FOUND, "目标会话不存在或已下线");
        }
        int affected = 0;
        for (SysOnlineSession row : rows) {
            refreshTokenService.revokeByUserAndDevice(row.getUserId(), row.getDeviceId());
            dsl.update(OS.table())
                    .set(OS.field("status", String.class),
                            SysOnlineSession.STATUS_OFFLINE)
                    .set(OS.field("offline_reason", String.class),
                            REASON_FORCE_LOGOUT)
                    .where(OS.field("id", Long.class).eq(row.getId()))
                    .execute();
            affected++;
            log.info("强制下线会话 userId={} deviceId={} ip={}", row.getUserId(), row.getDeviceId(),
                    row.getLoginIp());
        }
        // 定向强制下线同样必须让旧 access token 立即失效；否则客户端省略 X-Device-Id 即可继续使用。
        tokenVersionService.bumpUsers(rows.stream().map(SysOnlineSession::getUserId).distinct().toList());
        return affected;
    }

    // ------------------------------------------------------------------
    // 内部方法
    // ------------------------------------------------------------------

    /**
     * 批量获取最新姓名（display_name 是登录快照，用户改名后列表应展示最新值）。
     */
    private Map<Long, String> freshDisplayNames(List<SysOnlineSession> rows) {
        Set<Long> userIds = rows.stream().map(SysOnlineSession::getUserId).collect(java.util.stream.Collectors.toSet());
        if (userIds.isEmpty()) {
            return Map.of();
        }
        List<SysUser> users = SqlWriters.fetchList(dsl, USER, SysUser.class,
                DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("id", Long.class).in(userIds)));
        Map<Long, String> names = new LinkedHashMap<>();
        for (SysUser u : users) {
            names.put(u.getId(), u.getDisplayName());
        }
        return names;
    }

    /** device_id 可空等值条件：null 匹配 IS NULL，与唯一键 (user_id, device_id) 语义一致。 */
    private Condition deviceEq(String deviceId) {
        Field<String> f = OS.field("device_id", String.class);
        return deviceId == null ? f.isNull() : f.eq(deviceId);
    }

}

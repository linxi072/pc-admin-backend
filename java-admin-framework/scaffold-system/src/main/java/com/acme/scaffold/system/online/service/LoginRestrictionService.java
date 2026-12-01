package com.acme.scaffold.system.online.service;
import com.acme.scaffold.common.api.domain.PageQuery;

import com.acme.scaffold.common.api.domain.PageResult;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.mybatis.dsl.Condition;
import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.FetchSupport;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.permission.DataScope;
import com.acme.scaffold.security.permission.DataScopeConditions;
import com.acme.scaffold.security.token.service.RefreshTokenService;
import com.acme.scaffold.security.token.service.TokenVersionService;
import com.acme.scaffold.system.online.domain.model.SysLoginRestriction;
import com.acme.scaffold.system.online.domain.model.SysOnlineSession;
import com.acme.scaffold.system.online.domain.rule.RestrictionRules;
import com.acme.scaffold.system.online.domain.LoginRestrictionView;
import com.acme.scaffold.system.online.domain.RestrictLoginRequest;
import com.acme.scaffold.system.user.domain.model.SysUser;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Locale;
import java.util.List;
import java.util.Set;

import java.util.stream.Collectors;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

/**
 * 登录限制子域（从 {@link OnlineUserService} 抽离，C2 重构）。
 *
 * <p>职责：临时限制登录记录的写入 / 分页查询 / 主动解除 / 到期自动解除，
 * 以及「用户当前生效限制」查询（登录链路拦截用）。连带强制下线逻辑经由注入的
 * {@link OnlineUserService} 反向调用（通过接口约定 {@link #markOfflineByUser} 等价能力），
 * 但为避免循环依赖，吊销刷新令牌与置离线直接复用 {@link RefreshTokenService} 与 dsl，
 * 与抽离前行为一致。{@link OnlineUserService} 仅做委托，公开方法签名不变。
 */
@Service
@RequiredArgsConstructor
public class LoginRestrictionService {
    private static final String RESOURCE_CODE = "system:online";
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    private static final SqlTables.TableRef LR = SqlTables.SYS_LOGIN_RESTRICTION;
    private static final SqlTables.TableRef OS = SqlTables.SYS_ONLINE_SESSION;

    private final DSLContext dsl;
    private final SecurityContextFacade securityContextFacade;
    private final RefreshTokenService refreshTokenService;
    private final TokenVersionService tokenVersionService;

    /** 分页查询登录限制记录（结构化操作日志）。 */
    @DataScope(resourceCode = RESOURCE_CODE, name = "在线用户管理")
    public PageResult<LoginRestrictionView> restrictionPage(int page, int size, String username,
                                                            String status) {
        List<Condition> conds = new ArrayList<>();
        conds.add(DataScopeConditions.of(LR, null, "user_id"));
        String kw = username == null ? null : username.trim();
        if (StringUtils.hasText(kw)) {
            conds.add(SqlTables.SYS_LOGIN_RESTRICTION.field("username", String.class)
                    .like("%" + SqlWriters.likePattern(kw) + "%", '\\'));
        }
        if (StringUtils.hasText(status)) {
            conds.add(SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class).eq(status.trim().toUpperCase(Locale.ROOT)));
        }
        var pageQuery = PageQuery.of(page, size);
        PageResult<SysLoginRestriction> result = SqlWriters.page(dsl, LR,
                SysLoginRestriction.class, DSL.and(conds), pageQuery,
                SqlTables.SYS_LOGIN_RESTRICTION.field("restricted_at", java.time.LocalDateTime.class).desc(),
                SqlTables.SYS_LOGIN_RESTRICTION.field("id", Long.class).desc());
        List<LoginRestrictionView> views = result.records().stream()
                .map(r -> new LoginRestrictionView(
                        r.getId(), r.getUserId(), r.getUsername(), r.getDisplayName(), r.getReason(),
                        r.getDurationMinutes(), r.getRestrictedByName(), r.getRestrictedAt(),
                        r.getExpireAt(), r.getReleasedAt(), r.getReleaseType(), r.getStatus()))
                .toList();
        return new PageResult<>(result.page(), result.size(), result.total(), views);
    }

    /** 查询用户当前生效的限制（登录链路拦截用）；无则返回 null。 */
    public SysLoginRestriction findActiveRestriction(Long userId) {
        if (userId == null) {
            return null;
        }
        List<SysLoginRestriction> actives = SqlWriters.fetchList(dsl, LR,
                SysLoginRestriction.class,
                DSL.and(SqlTables.SYS_LOGIN_RESTRICTION.field("user_id", Long.class).eq(userId),
                        SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class)
                                .eq(SysLoginRestriction.STATUS_ACTIVE)));
        LocalDateTime now = LocalDateTime.now();
        return actives.stream()
                .filter(r -> RestrictionRules.isActive(r, now))
                .max((a, b) -> {
                    if (a.getExpireAt() == null) return b.getExpireAt() == null ? 0 : 1;
                    if (b.getExpireAt() == null) return -1;
                    return a.getExpireAt().compareTo(b.getExpireAt());
                })
                .orElse(null);
    }

    /**
     * 设置临时限制登录：写入限制记录并同步强制下线该用户全部在线会话。
     */
    @Transactional
    public Long restrict(Long userId, RestrictLoginRequest request) {
        SysUser user = FetchSupport.requirePresent(SqlWriters.fetchById(dsl, USER, SysUser.class, userId), "用户不存在");
        if (!RestrictionRules.isAllowedDuration(request.durationMinutes())) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "限制时长不合法");
        }
        if (findActiveRestriction(userId) != null) {
            throw new BusinessException(CommonErrorCode.CONFLICT, "该用户已被限制登录，请先解除");
        }

        LocalDateTime now = LocalDateTime.now();
        SysLoginRestriction restriction = new SysLoginRestriction();
        restriction.setUserId(userId);
        restriction.setUsername(user.getUsername());
        restriction.setDisplayName(user.getDisplayName());
        restriction.setReason(request.reason().trim());
        restriction.setDurationMinutes(request.durationMinutes());
        restriction.setRestrictedAt(now);
        restriction.setExpireAt(RestrictionRules.computeExpireAt(now, request.durationMinutes()));
        CurrentOperator operator = currentOperator();
        restriction.setRestrictedBy(operator.id());
        restriction.setRestrictedByName(operator.name());
        SqlWriters.insert(dsl, LR, restriction);

        // 连带强制下线：按用户全量吊销刷新令牌 + 全部在线会话置离线
        refreshTokenService.revokeByUser(userId);
        int offline = dsl.update(OS.table())
                .set(OS.field("status", String.class),
                        SysOnlineSession.STATUS_OFFLINE)
                .set(OS.field("offline_reason", String.class),
                        OnlineUserService.REASON_RESTRICTED)
                .where(OS.field("user_id", Long.class).eq(userId)
                        .and(OS.field("status", String.class)
                                .eq(SysOnlineSession.STATUS_ONLINE)))
                .execute();
        // access token 不携带 deviceId，仅清会话行无法阻止客户端省略/伪造设备头继续使用旧令牌。
        tokenVersionService.bumpUsers(List.of(userId));
        return restriction.getId();
    }

    /** 手动解除登录限制（幂等）：解除该用户全部生效中的限制记录。 */
    @Transactional
    public int release(Long userId) {
        if (userId == null) {
            return 0;
        }
        CurrentOperator operator = currentOperator();
        return dsl.update(LR.table())
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class), SysLoginRestriction.STATUS_RELEASED)
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("released_at", java.time.LocalDateTime.class), LocalDateTime.now())
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("released_by", Long.class), operator.id())
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("release_type", String.class), SysLoginRestriction.RELEASE_MANUAL)
                .where(SqlTables.SYS_LOGIN_RESTRICTION.field("user_id", Long.class).eq(userId)
                        .and(SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class)
                                .eq(SysLoginRestriction.STATUS_ACTIVE)))
                .execute();
    }

    /**
     * 到期自动解除（定时任务）：ACTIVE 且已过到期时间的限制记录置为 RELEASED。
     * 与登录链路的 {@link RestrictionRules#isActive} 口径互为兜底。
     *
     * @return 本次自动解除的条数
     */
    @Transactional
    public int releaseExpired() {
        int updated = dsl.update(LR.table())
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class), SysLoginRestriction.STATUS_RELEASED)
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("released_at", java.time.LocalDateTime.class), LocalDateTime.now())
                .set(SqlTables.SYS_LOGIN_RESTRICTION.field("release_type", String.class), SysLoginRestriction.RELEASE_AUTO_EXPIRED)
                .where(SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class)
                        .eq(SysLoginRestriction.STATUS_ACTIVE)
                        .and(SqlTables.SYS_LOGIN_RESTRICTION.field("expire_at", java.time.LocalDateTime.class).isNotNull())
                        .and(SqlTables.SYS_LOGIN_RESTRICTION.field("expire_at", java.time.LocalDateTime.class)
                                .lessOrEqual(LocalDateTime.now())))
                .execute();
        return updated;
    }

    /** 生效限制的用户 ID 集合（RESTRICTED 判定与筛选的唯一数据源）。 */
    public Set<Long> activeRestrictedUserIds(LocalDateTime now) {
        List<SysLoginRestriction> actives = SqlWriters.fetchList(dsl, LR,
                SysLoginRestriction.class,
                SqlTables.SYS_LOGIN_RESTRICTION.field("status", String.class)
                        .eq(SysLoginRestriction.STATUS_ACTIVE));
        return actives.stream()
                .filter(r -> RestrictionRules.isActive(r, now))
                .map(SysLoginRestriction::getUserId)
                .collect(Collectors.toSet());
    }

    private CurrentOperator currentOperator() {
        return securityContextFacade.getCurrentPrincipal()
                .map(p -> new CurrentOperator(p.userId(), p.displayName()))
                .orElse(new CurrentOperator(null, null));
    }

    private record CurrentOperator(Long id, String name) {
    }
}

package com.acme.scaffold.security.oauth2;

import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.error.SecurityErrorCode;
import com.acme.scaffold.security.online.LoginRestriction;
import com.acme.scaffold.security.online.LoginRestrictionDataPort;
import com.acme.scaffold.security.permission.PermissionService;
import com.acme.scaffold.security.user.UserAccount;
import com.acme.scaffold.security.user.UserAccountDataPort;
import java.time.LocalDateTime;
import java.util.Locale;
import java.util.Set;
import org.springframework.security.crypto.password.PasswordEncoder;

import org.springframework.stereotype.Component;

/**
 * OAuth2 {@code password} 授权模式的用户认证（零新增依赖）。
 *
 * <p>复用 {@link PermissionService} 聚合 {@code authorities}/{@code roles}，与登录主链路同源。</p>
 *
 * <p>账号状态守卫与交互式登录保持同一口径：{@code status=DISABLED/LOCKED}、{@code lockedUntil}
 * 未到期、{@code passwordExpired=1}（需改密）以及生效中的临时登录限制都会被拒绝，
 * 避免 {@code grant_type=password} 成为绕过登录侧策略的旁路。</p>
 *
 * <p>账号读取经 {@link UserAccountDataPort}（system 适配器实现）完成，security 不再直连
 * {@code system.entity.SysUserDO}（B1/B5 同款防腐层约束）。</p>
 */
@Component
public class OAuth2UserAuthenticator {

    private final PasswordEncoder passwordEncoder;
    private final PermissionService permissionService;
    private final UserAccountDataPort userAccountDataPort;
    private final LoginRestrictionDataPort restrictionPort;

    public OAuth2UserAuthenticator(PasswordEncoder passwordEncoder, PermissionService permissionService,
                                  UserAccountDataPort userAccountDataPort,
                                  LoginRestrictionDataPort restrictionPort) {
        this.passwordEncoder = passwordEncoder;
        this.permissionService = permissionService;
        this.userAccountDataPort = userAccountDataPort;
        this.restrictionPort = restrictionPort;
    }

    public record AuthenticatedUser(Long userId, String username, String displayName, Long tenantId,
                                    int tokenVersion, Set<String> authorities, Set<String> roles) {
    }

    /**
     * 校验用户名/密码并返回认证主体；失败统一以 {@link SecurityErrorCode#BAD_CREDENTIALS} 响应（防账号枚举）。
     */
    public AuthenticatedUser authenticate(String username, String password) {
        if (username == null || username.isBlank() || password == null || password.isBlank()) {
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
        }
        UserAccount user = userAccountDataPort.loadByUsername(username);
        if (user == null) {
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
        }
        // 账号状态守卫：与登录主链路同口径，避免 OAuth2 成为绕过锁定/禁用/改密的旁路
        assertUsable(user);
        if (!passwordEncoder.matches(password, user.passwordHash())) {
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
        }
        Set<String> authorities = permissionService.getPermissions(user.id());
        Set<String> roles = permissionService.getRoleCodes(user.id());
        int tokenVersion = user.tokenVersion() == null ? 1 : user.tokenVersion();
        return new AuthenticatedUser(user.id(), user.username(), user.displayName(),
                user.tenantId(), tokenVersion, authorities, roles);
    }

    /**
     * 账号可用性守卫：锁定（含锁定未到期）/ 禁用 / 需改密 / 临时登录限制一律拒绝签发令牌。
     */
    private void assertUsable(UserAccount user) {
        if ("DISABLED".equals(user.status())) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_DISABLED, "账号已禁用");
        }
        if (isLocked(user)) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_LOCKED, "账号已锁定，请稍后再试");
        }
        if (user.passwordExpired() != null && user.passwordExpired() == 1) {
            throw new BusinessException(SecurityErrorCode.MUST_CHANGE_PASSWORD, "请修改初始/重置密码后再登录");
        }
        LoginRestriction restriction = restrictionPort.findActive(user.id());
        if (restriction != null) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_RESTRICTED, restrictionMessage(restriction));
        }
    }

    private boolean isLocked(UserAccount user) {
        return "LOCKED".equals(user.status())
                || (user.lockedUntil() != null && user.lockedUntil().isAfter(LocalDateTime.now()));
    }

    private String restrictionMessage(LoginRestriction restriction) {
        if (restriction.expireAt() == null) {
            return SecurityErrorCode.ACCOUNT_RESTRICTED.message() + "（长期，请联系管理员）";
        }
        return SecurityErrorCode.ACCOUNT_RESTRICTED.message() + "，预计 "
                + restriction.expireAt().format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss", Locale.ROOT))
                + " 解除";
    }
}

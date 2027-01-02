package com.acme.scaffold.security.service;

import com.acme.scaffold.common.constant.CommonConstants;
import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.exception.BusinessException;
import com.acme.scaffold.security.captcha.CaptchaProperties;
import com.acme.scaffold.security.captcha.CaptchaService;
import com.acme.scaffold.security.dto.LoginCommand;
import com.acme.scaffold.security.dto.RefreshCommand;
import com.acme.scaffold.security.error.SecurityErrorCode;
import com.acme.scaffold.security.jwt.JwtProperties;
import com.acme.scaffold.security.jwt.JwtProvider;
import com.acme.scaffold.security.log.LoginLogRecorder;
import com.acme.scaffold.security.online.LoginRestriction;
import com.acme.scaffold.security.online.LoginRestrictionDataPort;
import com.acme.scaffold.security.online.OnlineSessionDataPort;
import com.acme.scaffold.security.password.ForgotPasswordRules;
import com.acme.scaffold.security.password.LockoutRules;
import com.acme.scaffold.security.password.PasswordHistoryService;
import com.acme.scaffold.security.password.PasswordPolicy;
import com.acme.scaffold.security.permission.PermissionService;
import com.acme.scaffold.security.token.rules.SessionLimitRules;
import com.acme.scaffold.security.token.service.RefreshTokenService;
import com.acme.scaffold.security.token.service.TokenVersionService;
import com.acme.scaffold.security.user.UserAccount;
import com.acme.scaffold.security.user.UserAccountDataPort;
import com.acme.scaffold.security.user.UserAccountPatch;
import com.acme.scaffold.security.vo.TokenView;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.Set;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;

import org.springframework.context.annotation.Lazy;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * 认证应用服务：登录、刷新、登出，负责密码校验、账号锁定、令牌签发与轮换。
 * 持久层经由防腐层端口（{@link UserAccountDataPort} / {@link LoginRestrictionDataPort} /
 * {@link OnlineSessionDataPort}）访问，security 不再直连 {@code system.entity} 或
 * {@code system.service}（B1/B5 同款模块边界约束）。
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class AuthService {

    /** 限制解除时间展示格式（yyyy-MM-dd HH:mm）。 */
    private static final DateTimeFormatter DATE_TIME_FORMATTER =
            DateTimeFormatter.ofPattern(CommonConstants.DATE_MINUTE_PATTERN, Locale.ROOT);

    private final UserAccountDataPort accountPort;
    private final PermissionService permissionService;
    private final JwtProvider jwtProvider;
    private final RefreshTokenService refreshTokenService;
    private final PasswordEncoder passwordEncoder;
    private final JwtProperties jwtProperties;
    private final SecurityContextFacade securityContextFacade;
    private final CaptchaService captchaService;
    private final CaptchaProperties captchaProperties;
    private final PasswordHistoryService passwordHistoryService;
    private final LoginLogRecorder loginLogRecorder;
    private final LoginRestrictionDataPort restrictionPort;
    private final OnlineSessionDataPort onlineSessionPort;
    private final TokenVersionService tokenVersionService;

    /**
     * 自注入代理：用于在本 Bean 内部以 {@code self.xxx()} 方式调用带 {@link Transactional} 的内部方法，
     * 使其经由 Spring 代理从而真正开启事务（直接调用 this 的内部方法会绕过代理、事务注解失效）。
     * 标注 {@link Lazy} 以打破「authService 依赖自身」导致的循环依赖（bean 尚在创建中即被请求）。
     */
    @Autowired
    @Lazy
    private AuthService self;

    /**
     * 账号密码登录（事务边界已收窄）。
     *
     * <p><b>性能优化要点</b>：本方法本身<b>不持有数据库事务</b>。仅执行「无连接开销」的校验与
     * CPU 密集运算——验证码校验、账号读取、<b>{@code bcrypt} 口令比对（~300ms 纯计算）</b>、
     * 临时限制 / 多端限制读取、权限聚合、JWT 签发。这些步骤不占用 Hikari 连接池连接。
     * 真正的 DB 写入（失败计数 / 多端挤占 / 刷新令牌签发 / 在线会话登记 / 审计日志）被拆分到
     * {@link #commitLoginSuccess} 与 {@link #recordLoginFailure} 两个<b>短事务</b>方法内，
     * 通过 {@code self} 代理进入事务，使连接仅在「写入瞬间」被占用（数十毫秒级），而非被
     * bcrypt 长时间空占，从而把登录并发拐点从「连接池上限」量级显著提升。</p>
     *
     * <p><b>{@code noRollbackFor = BusinessException} 是刻意为之</b>：登录失败路径唯一的写操作是
     * {@link #recordLoginFailure(UserAccount, String, String)}（累计失败次数 / 置 LOCKED），它执行后
     * 必然抛出 BusinessException 告知调用方失败。默认回滚规则会让这笔写入随异常一并撤销，导致
     * 「失败 N 次锁定账号」与渐进式锁定（设计文档 §5.3）<b>完全失效</b>。故该写操作以独立事务提交。</p>
     */
    public TokenView login(LoginCommand command, String ip, String userAgent, String deviceId) {
        // 验证码校验优先于密码校验：避免在验证码缺失/错误时消耗登录失败计数导致误锁账号（无 DB）
        if (captchaProperties.isEnabled()) {
            if (command.captchaToken() == null || command.captchaAnswer() == null) {
                throw loginFailure(command.username(), null, SecurityErrorCode.CAPTCHA_REQUIRED,
                        "请先获取并完成验证码", ip, userAgent);
            }
            if (!captchaService.verify(command.captchaToken(), command.captchaAnswer())) {
                throw loginFailure(command.username(), null, SecurityErrorCode.CAPTCHA_INVALID,
                        "验证码错误或已失效", ip, userAgent);
            }
        }
        // 读取账号（自动提交短连接，读后即归还，不在事务内占用连接）
        UserAccount user = accountPort.loadByUsername(command.username());
        if (user == null) {
            throw loginFailure(command.username(), null, SecurityErrorCode.BAD_CREDENTIALS,
                    "用户名或密码错误", ip, userAgent);
        }
        if (isLocked(user)) {
            throw loginFailure(user.username(), user.id(), SecurityErrorCode.ACCOUNT_LOCKED,
                    "账号已锁定，请稍后再试", ip, userAgent);
        }
        if ("DISABLED".equals(user.status())) {
            throw loginFailure(user.username(), user.id(), SecurityErrorCode.ACCOUNT_DISABLED,
                    "账号已禁用", ip, userAgent);
        }
        // CPU 密集：bcrypt 口令比对（~300ms，纯计算，无需 DB 连接 —— 必须在事务外完成）
        if (!passwordEncoder.matches(command.password(), user.passwordHash())) {
            self.recordLoginFailure(user, ip, userAgent);
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
        }
        // 设计文档 §5.3：被标记为「需改密」(password_expired=1) 的用户必须先改密再登录
        if (user.passwordExpired() != null && user.passwordExpired() == 1) {
            throw loginFailure(user.username(), user.id(), SecurityErrorCode.MUST_CHANGE_PASSWORD,
                    "请修改初始/重置密码后再登录", ip, userAgent);
        }
        // V27 在线用户管理：临时登录限制校验（DB 读，自动提交短连接）。置于密码校验之后——
        // 已认证方才有权得知「被限制」及其解除时间，未认证方只能得到通用错误，防账号状态探测。
        LoginRestriction restriction = restrictionPort.findActive(user.id());
        if (restriction != null) {
            throw loginFailure(user.username(), user.id(), SecurityErrorCode.ACCOUNT_RESTRICTED,
                    restrictionMessage(restriction), ip, userAgent);
        }

        // 多端登录限制：控制同一账号同时在线设备数（每个活跃刷新令牌即一个在线设备，读阶段在事务外）
        int maxSessions = jwtProperties.getMaxConcurrentSessions();
        SessionLimitRules.Decision decision = SessionLimitRules.Decision.ALLOW;
        if (maxSessions > 0) {
            int active = refreshTokenService.countActiveSessions(user.id());
            SessionLimitRules.Strategy strategy = "evict_oldest".equalsIgnoreCase(jwtProperties.getSessionEvictionStrategy())
                    ? SessionLimitRules.Strategy.EVICT_OLDEST
                    : SessionLimitRules.Strategy.REJECT;
            decision = SessionLimitRules.evaluate(active, maxSessions, strategy);
            if (decision == SessionLimitRules.Decision.REJECT) {
                throw loginFailure(user.username(), user.id(), SecurityErrorCode.TOO_MANY_SESSIONS,
                        "同一账号同时登录设备数已达上限 " + maxSessions, ip, userAgent);
            }
        }

        // 权限聚合 + JWT 签发（DB 读 + CPU，事务外），缩减后续短事务持连接时长
        CurrentPrincipal principal = buildPrincipal(user);
        String accessToken = jwtProvider.generateAccessToken(principal);
        // 进入短事务完成全部 DB 写入
        return self.commitLoginSuccess(user, accessToken, deviceId, ip, userAgent, decision);
    }

    /**
     * 登录成功短事务：仅包含 DB 写入（失败计数清零 + 多端挤占 + 刷新令牌签发 + 在线会话登记 + 审计日志）。
     * 通过 {@code self} 代理进入事务，使连接仅在写入瞬间被占用，避免被 bcrypt 等 CPU 运算空占。
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public TokenView commitLoginSuccess(UserAccount user, String accessToken, String deviceId,
                                        String ip, String userAgent, SessionLimitRules.Decision decision) {
        resetLoginFailure(user);
        int maxSessions = jwtProperties.getMaxConcurrentSessions();
        if (maxSessions > 0 && decision == SessionLimitRules.Decision.EVICT_OLDEST) {
            // 保留 maxSessions-1 个最新会话，其余（含本次将签发的）总计不超过上限
            refreshTokenService.revokeOldestSessions(user.id(), maxSessions - 1);
        }
        String refreshToken = refreshTokenService.issue(user.id(), "web", deviceId, userAgent, ip);
        // V27 在线用户管理：登记在线会话（upsert，供列表跟踪 / 强制下线 / 心跳）
        onlineSessionPort.registerSession(user.id(), user.username(), user.displayName(),
                deviceId, "web", ip, userAgent);
        // 登录成功落审计日志（REQUIRES_NEW 独立事务，供「报表管理 - 登录统计」取数）
        loginLogRecorder.record(user.username(), user.id(), true, null, ip, userAgent);
        return new TokenView(accessToken, refreshToken, jwtProperties.getAccessTokenTtl().getSeconds());
    }

    /**
     * 登录失败短事务：累计失败次数 / 渐进式锁定（写入后即便抛异常也提交，避免锁定机制失效）。
     * 通过 {@code self} 代理进入事务。
     */
    @Transactional(noRollbackFor = BusinessException.class)
    public void recordLoginFailure(UserAccount user, String ip, String userAgent) {
        handleLoginFailure(user);
        loginLogRecorder.record(user.username(), user.id(), false, SecurityErrorCode.BAD_CREDENTIALS.code(), ip, userAgent);
    }

    /** 限制登录的面向用户提示：长期限制提示联系管理员，限时限制附带预计解除时间。 */
    private String restrictionMessage(LoginRestriction restriction) {
        if (restriction.expireAt() == null) {
            return SecurityErrorCode.ACCOUNT_RESTRICTED.message() + "（长期，请联系管理员）";
        }
        return SecurityErrorCode.ACCOUNT_RESTRICTED.message() + "，预计 "
                + restriction.expireAt().format(DATE_TIME_FORMATTER) + " 解除";
    }

    /**
     * 记录一次登录失败审计（sys_login_log）并构造业务异常。
     *
     * <p>失败路径最终抛出 RuntimeException 导致登录主事务回滚，故失败日志必须由
     * {@link LoginLogRecorder} 以 REQUIRES_NEW 独立事务落库，否则异常登录记录将随回滚丢失，
     * 「登录统计 - 异常登录记录」永远空态。</p>
     *
     * @param username  尝试登录的用户名（用户不存在时为客户端的输入值）
     * @param userId    用户主键（用户不存在时传 null）
     * @param code      安全错误码（其 code() 即 failure_code，如 AUTH_001）
     * @param message   面向客户端的提示信息
     * @param ip        客户端 IP
     * @param userAgent 客户端 UA
     * @return 构造好的业务异常（由调用方 throw）
     */
    private BusinessException loginFailure(String username, Long userId, SecurityErrorCode code,
                                           String message, String ip, String userAgent) {
        loginLogRecorder.record(username, userId, false, code.code(), ip, userAgent);
        return new BusinessException(code, message);
    }

    @Transactional
    public TokenView refresh(RefreshCommand command) {
        Long userId = refreshTokenService.verify(command.refreshToken());
        UserAccount user = accountPort.loadById(userId);
        if (user == null || "DISABLED".equals(user.status())) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_DISABLED, "账号已禁用");
        }
        // 刷新令牌最长可达 30 天，若不复用登录期的账号状态校验，被锁定 / 标记需改密 / 临时受限的账号
        // 仍能凭手中旧令牌持续换取新 access token，登录侧的全部拦截被绕过（历史缺陷）。
        assertUsableForTokenIssue(user);
        CurrentPrincipal principal = buildPrincipal(user);
        String accessToken = jwtProvider.generateAccessToken(principal);
        String newRefresh = refreshTokenService.rotate(command.refreshToken());
        return new TokenView(accessToken, newRefresh, jwtProperties.getAccessTokenTtl().getSeconds());
    }

    @Transactional
    public void logout() {
        Long userId = securityContextFacade.requireCurrentPrincipal().userId();
        refreshTokenService.revokeByUser(userId);
        // 递增 tokenVersion：登出后已签发的 access token 立即失效。
        // 此前登出仅吊销刷新令牌，客户端未携带 X-Device-Id 时（会话校验被跳过），
        // 旧 access token 在剩余有效期内仍可继续访问受保护接口。
        tokenVersionService.bumpUser(userId);
        // V27：在线会话同步置离线，管理端「在线用户」列表即时反映
        onlineSessionPort.markOfflineByUser(userId, OnlineSessionDataPort.REASON_LOGOUT);
    }

    /**
     * 会话无关改密：闭合「首次登录 / 管理员重置后强制改密」链路。
     * <p>由「用户名 + 原密码」完成身份认证（无需已登录会话），因此被标记为
     * {@code password_expired=1}、无法走正常登录的用户，也能先改密再进入系统，
     * 避免「登录被拦却无法改密」的死锁。改密成功后清除 {@code password_expired} 并吊销全部刷新令牌。
     *
     * @param username     用户名
     * @param oldPassword  原密码（身份认证用）
     * @param newPassword  新密码
     */
    @Transactional
    public void changePassword(String username, String oldPassword, String newPassword) {
        UserAccount user = accountPort.loadByUsername(username);
        // 统一返回 BAD_CREDENTIALS，防止账号枚举（不区分「用户不存在」与「原密码错误」）
        if (user == null || !passwordEncoder.matches(oldPassword, user.passwordHash())) {
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或密码错误");
        }
        if (isLocked(user)) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_LOCKED, "账号已锁定，请稍后再试");
        }
        // 已禁用账号不得改密：否则禁用账号只要知道原密码即可改密、刷新 tokenVersion 并吊销会话
        if ("DISABLED".equals(user.status())) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_DISABLED, "账号已禁用");
        }
        // 设计文档 §5.3：禁止复用最近 5 次密码
        if (passwordHistoryService.isReused(user.id(), newPassword)) {
            throw new BusinessException(SecurityErrorCode.PASSWORD_REUSED, "不能与最近使用的密码相同");
        }
        PasswordPolicy.validate(newPassword);

        String encoded = passwordEncoder.encode(newPassword);
        int nextVersion = (user.tokenVersion() == null ? 1 : user.tokenVersion()) + 1;
        accountPort.updateById(user.id(), new UserAccountPatch(encoded, LocalDateTime.now(), 0, 0, null,
                nextVersion, null, null));
        invalidateTokenVersion(user.id());

        // 记录本次改密后的口令到密码历史，纳入「禁止复用最近 5 次」基线
        passwordHistoryService.record(user.id(), encoded);
        // 改密后吊销全部刷新令牌，强制使用新口令重新登录
        refreshTokenService.revokeByUser(user.id());
        // V27：在线会话同步置离线，管理端「在线用户」列表即时反映
        onlineSessionPort.markOfflineByUser(user.id(), OnlineSessionDataPort.REASON_PASSWORD_CHANGED);
    }

    /**
     * 「忘记密码」自助重置：以「用户名 + 手机号/邮箱核验」完成身份认证，无需原密码。
     *
     * <p>与 {@link #changePassword} 的分工：后者面向「知道原密码」的主动改密；
     * 本方法面向「忘记原密码」的自助找回。两者成功后的状态收敛完全一致
     * （新口令生效 + password_expired 清零 + 密码历史留痕 + 旧凭证全部失效）。</p>
     *
     * @param username    用户名
     * @param newPassword 新密码
     * @param mobile      手机号（与库中记录匹配，二选一）
     * @param email       邮箱（与库中记录匹配，二选一）
     */
    @Transactional
    public void forgotPassword(String username, String newPassword, String mobile, String email) {
        // 验证凭据充分性：手机号/邮箱至少提供一个（前端同效校验，服务端为权威）
        if (!ForgotPasswordRules.hasVerifier(mobile, email)) {
            throw new BusinessException(CommonErrorCode.VALIDATION_ERROR, "请填写手机号或邮箱用于身份验证");
        }
        // 密码强度策略：忘记密码重置同样要求合规
        PasswordPolicy.validate(newPassword);

        UserAccount user = accountPort.loadByUsername(username);
        // 统一返回 BAD_CREDENTIALS，防止账号枚举（不区分「用户不存在」与「验证信息不匹配」）
        if (user == null || !ForgotPasswordRules.verified(user.mobile(), user.email(), mobile, email)) {
            throw new BusinessException(SecurityErrorCode.BAD_CREDENTIALS, "用户名或验证信息不匹配");
        }
        if (isLocked(user)) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_LOCKED, "账号已锁定，请稍后再试");
        }
        if ("DISABLED".equals(user.status())) {
            throw new BusinessException(SecurityErrorCode.ACCOUNT_DISABLED, "账号已禁用");
        }
        // 设计文档 §5.3：禁止复用最近 5 次密码
        if (passwordHistoryService.isReused(user.id(), newPassword)) {
            throw new BusinessException(SecurityErrorCode.PASSWORD_REUSED, "不能与最近使用的密码相同");
        }

        String encoded = passwordEncoder.encode(newPassword);
        int nextVersion = (user.tokenVersion() == null ? 1 : user.tokenVersion()) + 1;
        accountPort.updateById(user.id(), new UserAccountPatch(encoded, LocalDateTime.now(), 0, 0, null,
                nextVersion, null, null));
        invalidateTokenVersion(user.id());

        // 记录本次重置后的口令到密码历史，纳入「禁止复用最近 5 次」基线
        passwordHistoryService.record(user.id(), encoded);
        // 重置后吊销全部刷新令牌，旧设备全部下线
        refreshTokenService.revokeByUser(user.id());
        // V27：在线会话同步置离线，管理端「在线用户」列表即时反映
        onlineSessionPort.markOfflineByUser(user.id(), OnlineSessionDataPort.REASON_PASSWORD_CHANGED);
    }

    /**
     * 失效进程内 token_version 缓存：改密 / 忘记密码直接经 accountPort 写库递增版本，
     * 必须同步失效缓存，否则不带 X-Device-Id 的旧 access token 在 30s 窗口内仍可通过校验。
     * 事务内写入时再挂一次 afterCommit 失效，封闭「提交前并发旧读回填」窗口。
     */
    private void invalidateTokenVersion(Long userId) {
        tokenVersionService.invalidateUser(userId);
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    tokenVersionService.invalidateUser(userId);
                }
            });
        }
    }

    private CurrentPrincipal buildPrincipal(UserAccount user) {
        Set<String> permissions = permissionService.getPermissions(user.id());
        Set<String> roles = permissionService.getRoleCodes(user.id());
        return new CurrentPrincipal(user.id(), user.username(), user.displayName(),
                user.tenantId(), "web", user.tokenVersion(), roles, permissions);
    }

    /**
     * 账号状态守卫：签发或续期令牌前必须通过的校验（登录与刷新共用同一口径）。
     *
     * <p>刷新令牌有效期远长于 access token，若不在续期时复核账号状态，被锁定 / 标记需改密 /
     * 临时受限的账号可凭手中旧令牌持续换取新凭证，使登录侧拦截形同虚设。</p>
     *
     * @param user 目标账号
     * @throws BusinessException 账号已锁定 / 需改密 / 处于临时登录限制中
     */
    private void assertUsableForTokenIssue(UserAccount user) {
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

    private void handleLoginFailure(UserAccount user) {
        // 原子自增失败计数：并发爆破时计数不再互相覆盖，渐进式锁定可真正生效
        int failed = accountPort.incrementFailedLoginCount(user.id());
        if (failed <= 0) {
            // 账号已不存在：无从计数，直接返回
            return;
        }
        // 设计文档 §5.3：渐进式锁定——达到阈值后锁定时长随失败次数递增，封顶 lockDurationMax
        if (LockoutRules.shouldLock(failed, jwtProperties.getMaxLoginFailures())) {
            Duration dur = LockoutRules.computeDuration(failed, jwtProperties.getMaxLoginFailures(),
                    jwtProperties.getLockDuration(), jwtProperties.getLockDurationMax());
            LocalDateTime lockedUntil = LocalDateTime.now().plus(dur);
            log.warn("账号锁定 username={} 失败次数={} 时长={}", user.username(), failed, dur);
            accountPort.updateById(user.id(), new UserAccountPatch(null, null, null, failed, lockedUntil,
                    null, null, "LOCKED"));
        } else {
            // 未达阈值只更新原子递增后的计数，不写回旧快照里的 status/lockedUntil：
            // 否则并发请求中较早的失败会覆盖另一线程刚写入的 LOCKED，造成短暂绕过锁定。
            accountPort.updateById(user.id(), new UserAccountPatch(null, null, null, failed, null,
                    null, null, null));
        }
    }

    private void resetLoginFailure(UserAccount user) {
        if (user.failedLoginCount() != null && user.failedLoginCount() > 0) {
            accountPort.updateById(user.id(), new UserAccountPatch(null, null, null, 0, null, null,
                    LocalDateTime.now(), null));
        } else {
            accountPort.updateById(user.id(), new UserAccountPatch(null, null, null, null, null, null,
                    LocalDateTime.now(), null));
        }
    }
}

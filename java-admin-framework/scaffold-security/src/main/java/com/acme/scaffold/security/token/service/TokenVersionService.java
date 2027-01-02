package com.acme.scaffold.security.token.service;

import com.acme.scaffold.mybatis.dsl.DSL;
import com.acme.scaffold.mybatis.dsl.DSLContext;
import com.acme.scaffold.mybatis.dsl.Record2;
import com.acme.scaffold.mybatis.dsl.SqlTables;
import com.acme.scaffold.mybatis.dsl.SqlWriters;
import com.acme.scaffold.security.token.rules.TokenVersionRules;
import java.time.Duration;
import java.util.Collection;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Token 版本服务：让「权限变更」能立即（最多一个缓存窗口）作废已签发凭证。
 *
 * <p>设计方案 §20 要求「权限变更后旧权限缓存与 Token 版本正确失效」。
 * 此前 {@code sys_user.token_version} 建了列、JWT 也带了 {@code tokenVersion} 声明，
 * 但<b>全链路没有任何一处递增或校验</b>——改掉某人的角色后，他手里的旧 token 依然畅通无阻，
 * 直到自然过期。本服务补齐这条闭环。
 *
 * <p>递增时机（bump）：用户-角色变更、密码重置、用户删除、角色数据权限变更。
 * 校验时机：每个已认证请求（见 {@link TokenVersionVerifier}）。
 */
@Slf4j
@Service
public class TokenVersionService {
    private static final SqlTables.TableRef USER = SqlTables.SYS_USER;

    /** 缓存窗口：默认 30 秒，即权限变更最迟 30 秒后全局生效。 */
    private static final long CACHE_TTL_MILLIS = Duration.ofSeconds(30).toMillis();

    private final DSLContext dsl;
    private final TokenVersionDataPort tokenVersionDataPort;
    private final TokenVersionCache cache;

    public TokenVersionService(DSLContext dsl, TokenVersionDataPort tokenVersionDataPort) {
        this(dsl, tokenVersionDataPort, new TokenVersionCache(CACHE_TTL_MILLIS));
    }

    /** 包级注入缓存构造，供离线单测直接验证缓存失效与代次屏障。 */
    TokenVersionService(DSLContext dsl, TokenVersionDataPort tokenVersionDataPort, TokenVersionCache cache) {
        this.dsl = dsl;
        this.tokenVersionDataPort = tokenVersionDataPort;
        this.cache = cache;
    }

    /**
     * 读取用户当前有效版本；用户不存在（或已逻辑删除）返回 {@code null}，
     * 账号被禁用返回 {@link TokenVersionRules#DISABLED_VERSION}，两者均使凭证失效。
     *
     * <p>状态与版本一次查询同取：禁用用户经事务提交后广播的踢下线事件可能因故障丢失，
     * 同步校验账号状态可作为兜底，避免「禁用后仍能凭未过期 JWT 访问」。</p>
     */
    public Integer currentVersion(Long userId) {
        if (userId == null) {
            return null;
        }
        long generation = cache.generation();
        Integer cached = cache.get(userId);
        if (cached != null) {
            return cached;
        }
        Record2<Integer, String> row = dsl.select(USER.field("token_version", Integer.class),
                        USER.field("status", String.class))
                .from(USER.table())
                .where(SqlWriters.withTenant(USER, DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("id", Long.class).eq(userId))))
                .fetchOne();
        Integer version = row == null ? null
                : TokenVersionRules.resolveVersion(row.value1(), row.value2());
        if (version != null) {
            // 仅当期间未发生 bump/clear 才回填，避免旧读覆盖新版本
            cache.putIfGeneration(userId, version, generation);
        }
        return version;
    }

    /** 凭证是否仍然有效：库里版本超前于凭证声明即失效。 */
    public boolean isValid(Long userId, Integer claimVersion) {
        return TokenVersionRules.isValid(claimVersion, currentVersion(userId));
    }

    /** 递增指定用户的版本（多对多角色变更、密码重置、删除等场景）。 */
    public void bumpUsers(Collection<Long> userIds) {
        Set<Long> ids = normalize(userIds);
        if (ids.isEmpty()) {
            return;
        }
        int updated = dsl.update(USER.table())
                .set(USER.field("token_version", Integer.class),
                        USER.field("token_version", Integer.class).plus(1))
                .where(SqlWriters.withTenant(USER, DSL.and(SqlWriters.notDeleted(USER),
                        USER.field("id", Long.class).in(ids))))
                .execute();
        cache.invalidate(ids);
        log.info("Token 版本递增 userIdCount={} affected={}", ids.size(), updated);
    }

    /**
     * 递增持有指定角色的全部用户版本（角色权限/数据范围变更场景）。
     *
     * <p>纯 N:N 下「角色变更」必须按角色反查用户，不能只改当前操作人。
     */
    public void bumpRoleHolders(Collection<Long> roleIds) {
        Set<Long> roleIdSet = normalize(roleIds);
        if (roleIdSet.isEmpty()) {
            return;
        }
        List<Long> userIds = tokenVersionDataPort.userIdsByRoleIds(roleIdSet);
        bumpUsers(userIds);
    }

    /** 单个用户递增的便捷方法。 */
    public void bumpUser(Long userId) {
        bumpUsers(userId == null ? List.of() : List.of(userId));
    }

    /**
     * 仅失效指定用户的进程内版本缓存（不触碰数据库版本号）。
     *
     * <p>供直接写库递增 {@code token_version} 的改密 / 忘记密码链路使用：
     * 避免重复调用 {@link #bumpUser} 造成版本号二次递增，同时推进缓存代次，
     * 使失效前的旧读回填被 {@code putIfGeneration} 拒绝。</p>
     */
    public void invalidateUser(Long userId) {
        if (userId == null) {
            return;
        }
        cache.invalidate(List.of(userId));
        log.debug("Token 版本缓存已失效 userId={}", userId);
    }

    /**
     * 缓存命中统计快照（V29 缓存监控页数据源）。
     *
     * @return 三元组：{命中数, 未命中数, 淘汰数}
     */
    public long[] cacheStats() {
        return cache.stats();
    }

    /** 当前缓存条目数。 */
    public int cacheSize() {
        return cache.size();
    }

    /** 缓存 TTL（毫秒），监控页展示配置值。 */
    public long cacheTtlMillis() {
        return cache.ttlMillis();
    }

    /**
     * 清空版本缓存（监控页「清理」操作）。
     *
     * <p>清理后下一次版本校验回源 {@code sys_user}，属于「牺牲一次查询换一致性」，
     * 无正确性风险；已签发凭证不受影响（版本号事实不变，只是重新加载）。
     */
    public void clearCache() {
        cache.clear();
    }

    private Set<Long> normalize(Collection<Long> ids) {
        if (ids == null) {
            return Set.of();
        }
        return ids.stream().filter(java.util.Objects::nonNull).collect(Collectors.toSet());
    }
}

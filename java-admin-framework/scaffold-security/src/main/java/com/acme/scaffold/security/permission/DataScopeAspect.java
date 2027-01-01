package com.acme.scaffold.security.permission;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.annotation.Around;
import org.aspectj.lang.annotation.Aspect;
import org.aspectj.lang.reflect.MethodSignature;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.AnnotationUtils;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;

/**
 * 数据权限切面：把 {@link DataScope} 标注的方法与「范围解析」解耦。
 *
 * <p>此前 {@code DataScope} 注解零使用，每个需要过滤的 Service 都要自己调
 * {@link DataScopeProvider#resolve}、自己判空、自己拼条件——漏一处就是越权。
 * 改为切面统一解析并写入 {@link DataScopeContext}，Service 侧只消费条件。
 *
 * <p>无登录主体（定时任务、内部调用）按「不限制」处理并记 DEBUG 日志：
 * 这类调用没有"谁在看"的语义，强行套用用户范围反而会让定时任务查不到数据。
 *
 * <p>超管放行（D1 修复）：主体持有 {@code SUPER_ADMIN} 角色时直接按「不限制」处理，不再走规则解析。
 * 起因是各资源默认未预置 {@code sys_role_data_scope} 规则，默认兜底策略 SELF 会让超管
 * 只能看到自己名下数据——新建用户/部门后列表为空、详情 404。超管已持有全部权限码，
 * 放行不扩大其可访问面；规则解析仍对普通角色生效，fail-closed 语义不变。
 *
 * <p>{@link Order#HIGHEST_PRECEDENCE}：本切面须为最外层通知。机构树等热点读在
 * {@code @Cacheable} 上以「数据权限范围签名」为键，缓存键在缓存拦截器内计算，
 * 必须保证此时 {@link DataScopeContext} 已由本切面写入；若切面晚于缓存拦截器执行，
 * 键会恒为 {@code ALL} 而把受限用户的树误并入管理员缓存，造成越权可见。
 */
@Slf4j
@Aspect
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@RequiredArgsConstructor
public class DataScopeAspect {

    private final DataScopeProvider dataScopeProvider;
    private final SecurityContextFacade securityContextFacade;
    private final DataScopeProperties properties;

    // 单点 @annotation 绑定 + 手动解析注解（含类级别），避免 "@annotation(x) || @within(x)" 这种
    // OR 组合绑定切点带来的参数绑定失败：当连接点仅经 @within 命中（类级别标注）时，AspectJ 无法
    // 注入内部 JoinPointMatch，会抛 "Required to bind 2 arguments, but only bound 1
    // (JoinPointMatch was NOT bound in invocation)"，导致用户/部门/待办/流程等所有模块同时异常。
    // AnnotationUtils.findAnnotation 会沿方法→声明类向上查找，方法级与类级 @DataScope 均可命中。
    @Around("@annotation(com.acme.scaffold.security.permission.DataScope)")
    public Object around(ProceedingJoinPoint joinPoint) throws Throwable {
        DataScope dataScope = AnnotationUtils.findAnnotation(
                ((MethodSignature) joinPoint.getSignature()).getMethod(), DataScope.class);
        if (dataScope == null) {
            return joinPoint.proceed();
        }
        DataScopeResult result = resolve(dataScope.resourceCode());
        Long userId = securityContextFacade.getCurrentPrincipal()
                .map(p -> p.userId())
                .orElse(null);
        // 保存外层范围：嵌套 @DataScope（如外层列表方法调用内层受限查询）结束时
        // 必须恢复外层上下文，不能直接 clear，否则外层后续查询会因上下文缺失 fail-closed
        DataScopeContext.Scope previous = DataScopeContext.current();
        DataScopeContext.set(new DataScopeContext.Scope(userId, result));
        try {
            return joinPoint.proceed();
        } finally {
            if (previous == null) {
                DataScopeContext.clear();
            } else {
                DataScopeContext.set(previous);
            }
        }
    }

    /** 包级可见以便单测直接验证「超管放行 / 普通角色走规则解析」两条分支。 */
    DataScopeResult resolve(String resourceCode) {
        return securityContextFacade.getCurrentPrincipal()
                .map(p -> isSuperAdmin(p)
                        ? bypassForSuperAdmin(p, resourceCode)
                        : dataScopeProvider.resolve(p.userId(), resourceCode))
                .orElseGet(() -> {
                    log.warn("无登录主体，数据范围按 fail-closed 回落仅本人: resourceCode={}", resourceCode);
                    return DataScopeResult.ofPolicy(DataScopeDefaultPolicy.SELF);
                });
    }

    /**
     * 超管判定：持有配置的超管角色码（默认 {@code SUPER_ADMIN}）即放行。
     * 关闭 {@code app.datascope.super-admin-bypass} 后超管同样走规则解析。
     */
    private boolean isSuperAdmin(CurrentPrincipal principal) {
        if (!properties.isSuperAdminBypass()) {
            return false;
        }
        String roleCode = properties.getSuperAdminRoleCode();
        return roleCode != null && principal.roles() != null && principal.roles().contains(roleCode);
    }

    private DataScopeResult bypassForSuperAdmin(CurrentPrincipal principal, String resourceCode) {
        log.debug("超管数据范围放行: userId={} resourceCode={}", principal.userId(), resourceCode);
        return DataScopeResult.all();
    }
}

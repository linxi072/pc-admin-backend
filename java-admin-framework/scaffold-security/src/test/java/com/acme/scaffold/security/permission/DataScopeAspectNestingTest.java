package com.acme.scaffold.security.permission;

import com.acme.scaffold.common.context.CurrentPrincipal;
import com.acme.scaffold.common.context.SecurityContextFacade;
import org.aspectj.lang.ProceedingJoinPoint;
import org.aspectj.lang.reflect.MethodSignature;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class DataScopeAspectNestingTest {

    @DataScope(resourceCode = "outer")
    static void outerMethod() {
    }

    @DataScope(resourceCode = "inner")
    static void innerMethod() {
    }

    private static MethodSignature signature(String methodName) throws NoSuchMethodException {
        Method method = DataScopeAspectNestingTest.class.getDeclaredMethod(methodName);
        return (MethodSignature) Proxy.newProxyInstance(
                DataScopeAspectNestingTest.class.getClassLoader(),
                new Class<?>[]{MethodSignature.class},
                (proxy, invoked, args) -> "getMethod".equals(invoked.getName()) ? method : null);
    }

    @FunctionalInterface
    private interface ThrowingBody {
        Object call() throws Throwable;
    }

    private static ProceedingJoinPoint joinPoint(MethodSignature sig, ThrowingBody body) {
        return (ProceedingJoinPoint) Proxy.newProxyInstance(
                DataScopeAspectNestingTest.class.getClassLoader(),
                new Class<?>[]{ProceedingJoinPoint.class},
                (proxy, invoked, args) -> switch (invoked.getName()) {
                    case "getSignature" -> sig;
                    case "proceed" -> body.call();
                    default -> null;
                });
    }

    @Test
    void nestedDataScopeShouldRestoreOuterScopeAfterInnerReturns() throws Throwable {
        DataScopeProvider provider = (userId, resourceCode) ->
                "outer".equals(resourceCode) ? DataScopeResult.all() : DataScopeResult.self();
        CurrentPrincipal principal = new CurrentPrincipal(7L, "u", "u", 1L, "web", 1, Set.of(), Set.of());
        SecurityContextFacade facade = new SecurityContextFacade() {
            @Override
            public Optional<CurrentPrincipal> getCurrentPrincipal() {
                return Optional.of(principal);
            }

            @Override
            public CurrentPrincipal requireCurrentPrincipal() {
                return principal;
            }
        };
        DataScopeAspect aspect = new DataScopeAspect(provider, facade, new DataScopeProperties());

        ProceedingJoinPoint inner = joinPoint(signature("innerMethod"), () -> {
            assertEquals(DataScopeResult.self(), DataScopeContext.current().result());
            return "inner";
        });
        ProceedingJoinPoint outer = joinPoint(signature("outerMethod"), () -> {
            assertEquals(DataScopeResult.all(), DataScopeContext.current().result());
            aspect.around(inner);
            assertEquals(DataScopeResult.all(), DataScopeContext.current().result(),
                    "内层 @DataScope 返回后应恢复外层范围，而非清空上下文");
            return "outer";
        });

        assertEquals("outer", aspect.around(outer));
        assertNull(DataScopeContext.current());
    }
}

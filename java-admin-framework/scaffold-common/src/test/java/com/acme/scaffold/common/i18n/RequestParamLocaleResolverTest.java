package com.acme.scaffold.common.i18n;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.junit.jupiter.api.Test;

import java.lang.reflect.Proxy;
import java.util.Locale;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RequestParamLocaleResolverTest {

    private static HttpServletRequest request(Map<String, String> params) {
        return (HttpServletRequest) Proxy.newProxyInstance(
                RequestParamLocaleResolverTest.class.getClassLoader(),
                new Class<?>[]{HttpServletRequest.class},
                (proxy, method, args) -> {
                    if ("getParameter".equals(method.getName())) {
                        return params.get(args[0]);
                    }
                    if ("getSession".equals(method.getName())) {
                        throw new AssertionError("无状态语言解析不得访问 HttpSession");
                    }
                    return null;
                });
    }

    private static HttpServletResponse noSessionResponse() {
        return (HttpServletResponse) Proxy.newProxyInstance(
                RequestParamLocaleResolverTest.class.getClassLoader(),
                new Class<?>[]{HttpServletResponse.class},
                (proxy, method, args) -> {
                    if ("addCookie".equals(method.getName())) {
                        throw new AssertionError("无状态语言解析不得写 Cookie");
                    }
                    return null;
                });
    }

    @Test
    void shouldResolveFromRequestParameterWithoutSession() {
        RequestParamLocaleResolver resolver = new RequestParamLocaleResolver("lang", Locale.SIMPLIFIED_CHINESE);
        assertEquals(Locale.SIMPLIFIED_CHINESE, resolver.resolveLocale(request(Map.of("lang", "zh_CN"))));
        assertEquals(Locale.US, resolver.resolveLocale(request(Map.of("lang", "en-US"))));
        assertEquals(Locale.SIMPLIFIED_CHINESE, resolver.resolveLocale(request(Map.of())));
        // LocaleChangeInterceptor 会调用 setLocale：必须为空操作且不创建会话
        resolver.setLocale(request(Map.of()), noSessionResponse(), Locale.US);
    }
}

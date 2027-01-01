package com.acme.scaffold.common.web;

import jakarta.servlet.http.HttpServletRequest;

/**
 * Servlet 请求路径归一：剥离可配置的 {@code context-path}，得到应用内部路径
 * （如 {@code /api/auth/login}），供限流、混沌控制面等路径白名单统一判定。
 *
 * <p>{@link HttpServletRequest#getRequestURI()} 在部署了
 * {@code server.servlet.context-path}（本框架由 {@code APP_API_CONTEXT_PATH} 提供）时
 * 会带上上下文前缀，而注解声明的控制器路径与故障规则模式均为应用内部路径；
 * 直接用原始 URI 做等值/前缀匹配会导致登录限流与混沌控制面保护静默失效。</p>
 */
public final class ServletPaths {

    private ServletPaths() {
    }

    /**
     * 返回去掉上下文路径后的应用内部路径，始终以 {@code /} 开头。
     * 无上下文路径或入参为 null 时返回原始路径（或 {@code /}）。
     */
    public static String withinApplication(HttpServletRequest request) {
        if (request == null) {
            return "/";
        }
        String uri = request.getRequestURI();
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && !"/".equals(contextPath)
                && uri.startsWith(contextPath)
                && (uri.length() == contextPath.length() || uri.charAt(contextPath.length()) == '/')) {
            uri = uri.substring(contextPath.length());
        }
        return uri.startsWith("/") ? uri : "/" + uri;
    }
}

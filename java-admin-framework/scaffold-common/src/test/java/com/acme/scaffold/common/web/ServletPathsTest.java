package com.acme.scaffold.common.web;

import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 上下文路径归一回归（认证限流与混沌控制面共用口径）。 */
class ServletPathsTest {

    @Test
    void stripsConfiguredContextPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("POST", "/app/api/auth/login");
        request.setContextPath("/app");
        assertEquals("/api/auth/login", ServletPaths.withinApplication(request));
    }

    @Test
    void keepsApplicationRelativePathWhenNoContextPath() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/auth/captcha");
        assertEquals("/api/auth/captcha", ServletPaths.withinApplication(request));
    }

    @Test
    void doesNotStripPartialSegmentPrefix() {
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/application/api/auth/login");
        request.setContextPath("/app");
        assertEquals("/application/api/auth/login", ServletPaths.withinApplication(request));
    }
}

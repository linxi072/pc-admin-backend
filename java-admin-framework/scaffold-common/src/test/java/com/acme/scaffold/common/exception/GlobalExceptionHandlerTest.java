package com.acme.scaffold.common.exception;

import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.i18n.I18nService;
import org.junit.jupiter.api.Test;
import org.springframework.context.support.StaticMessageSource;
import org.springframework.http.HttpMethod;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.web.servlet.resource.NoResourceFoundException;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 特性禁用 404 在上下文路径下仍返回 FEATURE_DISABLED 的回归。 */
class GlobalExceptionHandlerTest {

    @Test
    void disabledFeatureUnderContextPathReturnsFeatureDisabled() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new I18nService(new StaticMessageSource()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ctx/api/system/chaos/faults");
        request.setContextPath("/ctx");
        NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "/ctx/api/system/chaos/faults");

        assertEquals(CommonErrorCode.FEATURE_DISABLED.code(),
                handler.handleNotFound(ex, request).getBody().getCode());
    }

    @Test
    void otherMissingResourcesStillReturnNotFound() {
        GlobalExceptionHandler handler = new GlobalExceptionHandler(new I18nService(new StaticMessageSource()));
        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/ctx/api/system/unknown");
        request.setContextPath("/ctx");
        NoResourceFoundException ex = new NoResourceFoundException(HttpMethod.GET, "/ctx/api/system/unknown");

        assertEquals(CommonErrorCode.NOT_FOUND.code(),
                handler.handleNotFound(ex, request).getBody().getCode());
    }
}

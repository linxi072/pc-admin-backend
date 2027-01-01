package com.acme.scaffold.observability.export;

import com.acme.scaffold.common.tenant.TenantContext;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** OtlpTracingFilter 在部署上下文路径下按应用内部路径记录 http.route 的回归。 */
class OtlpTracingFilterRouteTest {

    @AfterEach
    void clearTenant() {
        TenantContext.clear();
    }

    private static OtlpSpan capture(String requestPath, String contextPath) throws Exception {
        List<OtlpSpan> captured = new ArrayList<>();
        SpanExporter exporter = new SpanExporter() {
            @Override
            public boolean isEnabled() {
                return true;
            }

            @Override
            public void export(List<OtlpSpan> spans) {
                captured.addAll(spans);
            }
        };
        MockHttpServletRequest request = new MockHttpServletRequest("GET", requestPath);
        if (contextPath != null && !contextPath.isEmpty()) {
            request.setContextPath(contextPath);
        }
        OtlpTracingFilter filter = new OtlpTracingFilter(List.of(exporter));
        filter.doFilterInternal(request, new MockHttpServletResponse(), (req, res) -> { });
        assertEquals(1, captured.size());
        return captured.get(0);
    }

    private static String routeOf(OtlpSpan span) {
        return span.attributes.stream()
                .filter(a -> "http.route".equals(a.key))
                .map(a -> a.value)
                .findFirst()
                .orElse(null);
    }

    @Test
    void routeShouldStripContextPathFromSpanNameAndAttribute() throws Exception {
        OtlpSpan span = capture("/ctx/api/order/1", "/ctx");
        assertEquals("GET /api/order/1", span.name);
        assertEquals("/api/order/1", routeOf(span));
    }

    @Test
    void routeShouldKeepApplicationPathWhenNoContextPath() throws Exception {
        OtlpSpan span = capture("/api/order/1", "");
        assertEquals("GET /api/order/1", span.name);
        assertEquals("/api/order/1", routeOf(span));
        assertTrue(span.traceId.length() == 32);
    }
}

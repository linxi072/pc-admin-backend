package com.acme.scaffold.chaos;

import com.acme.scaffold.chaos.dto.ChaosArmRequest;
import com.acme.scaffold.chaos.model.ChaosFault;
import com.acme.scaffold.chaos.model.ChaosFaultType;
import com.acme.scaffold.common.exception.BusinessException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.servlet.FilterChain;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletRequest;
import org.springframework.mock.web.MockHttpServletResponse;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 混沌过滤器 JSON 响应编码与服务入参边界回归。 */
class ChaosFilterTest {

    @Test
    void errorDescriptionWithSpecialCharactersProducesValidJson() throws Exception {
        ChaosRegistry registry = new ChaosRegistry();
        String description = "quote \" slash \\ newline \n ctrl \u0001";
        registry.arm(new ChaosFault("f1", ChaosFaultType.ERROR, "/api/**", 0, 503, 1.0, description));
        ChaosProperties props = new ChaosProperties();
        props.setEnabled(true);
        ChaosFilter filter = new ChaosFilter(registry, props);

        MockHttpServletRequest request = new MockHttpServletRequest("GET", "/api/order/1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] chainCalled = {false};
        FilterChain chain = (req, res) -> chainCalled[0] = true;

        filter.doFilter(request, response, chain);

        assertFalse(chainCalled[0], "ERROR 故障应短路请求链");
        assertEquals(503, response.getStatus());
        JsonNode body = new ObjectMapper().readTree(response.getContentAsString());
        assertEquals("CHAOS_ERROR", body.get("code").asText());
        assertEquals("injected chaos error: " + description, body.get("message").asText());
    }

    @Test
    void serviceRejectsUnboundedLatencyAndInvalidStatus() {
        ChaosService service = new ChaosService(new ChaosRegistry());
        assertThrows(BusinessException.class, () -> service.arm(
                new ChaosArmRequest(ChaosFaultType.LATENCY, "/api/**", 600_001, null, null, "too long")));
        assertThrows(BusinessException.class, () -> service.arm(
                new ChaosArmRequest(ChaosFaultType.ERROR, "/api/**", null, 200, null, "invalid status")));
        assertThrows(BusinessException.class, () -> service.arm(
                new ChaosArmRequest(ChaosFaultType.ERROR, "/api/{id", null, 500, null, "bad ant pattern")));
    }

    @Test
    void controlPlaneAlwaysBypassesFaultInjection() throws Exception {
        ChaosRegistry registry = new ChaosRegistry();
        registry.arm(new ChaosFault("f1", ChaosFaultType.ERROR, "/**", 0, 503, 1.0, "all"));
        ChaosProperties props = new ChaosProperties();
        props.setEnabled(true);
        ChaosFilter filter = new ChaosFilter(registry, props);

        MockHttpServletRequest request = new MockHttpServletRequest("DELETE", "/api/system/chaos/faults/f1");
        MockHttpServletResponse response = new MockHttpServletResponse();
        boolean[] chainCalled = {false};
        filter.doFilter(request, response, (req, res) -> chainCalled[0] = true);
        assertTrue(chainCalled[0], "控制面请求不应被 /** 故障规则拦截");
        assertEquals(200, response.getStatus());
    }
}

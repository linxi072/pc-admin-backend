package com.acme.scaffold.admin.logging;

import ch.qos.logback.classic.Level;
import ch.qos.logback.classic.spi.LoggingEvent;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

/** JSON 日志编码器的单行合法性与特殊字符转义回归。 */
class JsonLogEncoderTest {

    @Test
    void encodesSpecialCharactersAsSingleLineValidJson() throws Exception {
        LoggingEvent event = new LoggingEvent();
        event.setLevel(Level.WARN);
        event.setLoggerName("com.acme.test");
        event.setThreadName("main");
        event.setFormattedMessage("quote \" slash \\ newline \n tab \t ctrl \u0001");
        event.setMDCPropertyMap(java.util.Map.of("traceId", "abc123"));

        byte[] encoded = new JsonLogEncoder().encode(event);
        String line = new String(encoded, StandardCharsets.UTF_8);
        assertEquals(1, line.split("\n", -1).length - 1, "日志必须为单行，禁止换行注入");
        JsonNode node = new ObjectMapper().readTree(line);
        assertEquals("WARN", node.get("level").asText());
        assertEquals(event.getFormattedMessage(), node.get("message").asText());
        assertEquals("abc123", node.get("traceId").asText());
        assertFalse(line.contains("\r"));
    }
}

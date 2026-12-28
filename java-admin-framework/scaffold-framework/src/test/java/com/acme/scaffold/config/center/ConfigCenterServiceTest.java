package com.acme.scaffold.config.center;

import com.acme.scaffold.common.event.EventPublisher;
import com.acme.scaffold.common.event.DomainEvent;
import java.util.Map;
import java.util.Optional;
import java.util.List;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 配置中心快照白名单与脱敏回归。 */
class ConfigCenterServiceTest {

    @Test
    void snapshotEnforcesPrefixWhitelistAndMasksSensitiveValues() {
        Map<String, String> all = Map.of(
                "app.name", "demo",
                "app.security.jwt.secret", "plain-jwt-secret",
                "spring.datasource.password", "db-password");
        ConfigCenterProperties props = new ConfigCenterProperties();
        ConfigCenterService service = new ConfigCenterService(port(all), new EventPublisher() {
            @Override
            public void publish(DomainEvent event) {
            }

            @Override
            public void publishAll(List<? extends DomainEvent> events) {
            }
        }, props);

        Map<String, String> snapshot = service.snapshot(null);
        assertEquals("demo", snapshot.get("app.name"));
        assertEquals("******", snapshot.get("app.security.jwt.secret"));
        assertFalse(snapshot.containsKey("spring.datasource.password"));
        // 显式前缀不能越出白名单
        assertTrue(service.snapshot("spring.datasource").isEmpty());

        props.setSnapshotPrefix("");
        assertTrue(service.snapshot(null).isEmpty(), "空白名单必须 fail-closed，不能回显全部配置");
    }

    @Test
    void snapshotMasksCustomSensitiveKeysAndFailsClosedOnBadPattern() {
        Map<String, String> all = Map.of(
                "app.datasource.pwd", "db-pwd",
                "app.oss.accessKeyId", "ak-value",
                "app.ssl.privateKey", "pk-value",
                "app.webhook.authorization", "bearer-value",
                "app.custom.license", "license-value",
                "app.feature.enabled", "true");
        ConfigCenterProperties props = new ConfigCenterProperties();
        ConfigCenterService service = new ConfigCenterService(port(all), new EventPublisher() {
            @Override
            public void publish(DomainEvent event) {
            }

            @Override
            public void publishAll(List<? extends DomainEvent> events) {
            }
        }, props);

        Map<String, String> snapshot = service.snapshot(null);
        assertEquals("******", snapshot.get("app.datasource.pwd"));
        assertEquals("******", snapshot.get("app.oss.accessKeyId"));
        assertEquals("******", snapshot.get("app.ssl.privateKey"));
        assertEquals("******", snapshot.get("app.webhook.authorization"));
        assertEquals("******", snapshot.get("app.custom.license"));
        assertEquals("true", snapshot.get("app.feature.enabled"));

        // 自定义敏感键正则与非法正则 fail-closed
        props.setSensitiveKeyPattern("(?i)(enabled)");
        assertEquals("******", service.snapshot(null).get("app.feature.enabled"));
        assertEquals("db-pwd", service.snapshot(null).get("app.datasource.pwd"));
        props.setSensitiveKeyPattern("[unclosed");
        assertTrue(service.snapshot(null).values().stream().allMatch("******"::equals));
    }

    private static ConfigCenterPort port(Map<String, String> values) {
        return new ConfigCenterPort() {
            @Override
            public String type() {
                return "test";
            }

            @Override
            public boolean supportsDynamicRefresh() {
                return false;
            }

            @Override
            public Optional<String> getProperty(String key) {
                return Optional.ofNullable(values.get(key));
            }

            @Override
            public Map<String, String> snapshot() {
                return values;
            }

            @Override
            public int refresh() {
                return values.size();
            }
        };
    }
}

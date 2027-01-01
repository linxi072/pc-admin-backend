package com.acme.scaffold.monitor.alert;

import com.acme.scaffold.common.api.Result;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 告警接收端点令牌校验（fail-closed + 定长比较）回归。 */
class AlertWebhookControllerTest {

    @Test
    void rejectsDisabledMissingAndWrongToken() {
        AlertProperties props = new AlertProperties();
        AlertProperties.Webhook webhook = props.getWebhook();
        AlertReceiverService receiver = new AlertReceiverService(props, e -> { });
        AlertWebhookController controller = new AlertWebhookController(receiver, props);
        AlertPayload payload = payload();

        webhook.setEnabled(false);
        webhook.setToken("s3cr3t-token");
        ResponseEntity<Result<?>> disabled = controller.webhook(payload, "s3cr3t-token");
        assertEquals(503, disabled.getStatusCode().value());
        assertEquals("ALERT_WEBHOOK_DISABLED", disabled.getBody().code());

        webhook.setEnabled(true);
        webhook.setToken("");
        ResponseEntity<Result<?>> missing = controller.webhook(payload, "");
        assertEquals(503, missing.getStatusCode().value());
        assertEquals("ALERT_WEBHOOK_TOKEN_MISSING", missing.getBody().code());

        webhook.setToken("s3cr3t-token");
        assertEquals(401, controller.webhook(payload, null).getStatusCode().value());
        ResponseEntity<Result<?>> wrong = controller.webhook(payload, "s3cr3t-tokeN");
        assertEquals(401, wrong.getStatusCode().value());
        assertEquals("ALERT_TOKEN_INVALID", wrong.getBody().code());
        assertEquals(0, receiver.inboxSize(), "鉴权失败不得入箱");
    }

    @Test
    void acceptsMatchingTokenOnly() {
        AlertProperties props = new AlertProperties();
        props.getWebhook().setToken("s3cr3t-token");
        AlertReceiverService receiver = new AlertReceiverService(props, e -> { });
        AlertWebhookController controller = new AlertWebhookController(receiver, props);

        ResponseEntity<Result<?>> accepted = controller.webhook(payload(), "s3cr3t-token");
        assertEquals(202, accepted.getStatusCode().value());
        assertTrue(accepted.getBody().isSuccess());
        assertEquals(1, receiver.inboxSize());

        ResponseEntity<Result<?>> empty = controller.webhook(null, "s3cr3t-token");
        assertEquals(400, empty.getStatusCode().value());
        assertEquals("ALERT_EMPTY", empty.getBody().code());
    }

    private static AlertPayload payload() {
        AlertPayload p = new AlertPayload();
        AlertPayload.Alert a = new AlertPayload.Alert();
        a.status = "firing";
        a.labels = Map.of("alertname", "HighCpu", "severity", "critical");
        a.annotations = Map.of("summary", "cpu > 90%");
        p.alerts = List.of(a);
        return p;
    }
}

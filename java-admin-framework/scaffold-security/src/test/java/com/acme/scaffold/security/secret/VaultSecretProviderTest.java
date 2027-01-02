package com.acme.scaffold.security.secret;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.Map;
import java.util.Optional;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Vault 密钥源区分「键不存在」与「Vault 不可用」的回归。 */
class VaultSecretProviderTest {

    private HttpServer server;
    private String address;

    @BeforeEach
    void startServer() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/secret/data/admin/jwt", exchange -> {
            int status = switch (exchange.getRequestMethod()) {
                case "GET" -> 200;
                default -> 500;
            };
            byte[] body = "{\"data\":{\"data\":{\"value\":\"real-secret\"}}}"
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(status, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/v1/secret/data/admin/err", exchange -> {
            byte[] body = "{\"errors\":[\"permission denied\"]}".getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(403, body.length);
            exchange.getResponseBody().write(body);
            exchange.close();
        });
        server.createContext("/v1/secret/data/admin/missing", exchange -> {
            exchange.sendResponseHeaders(404, -1);
            exchange.close();
        });
        server.start();
        address = "http://127.0.0.1:" + server.getAddress().getPort();
    }

    @AfterEach
    void stopServer() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    void resolvesValueAndTreatsMissingKeyAsEmpty() {
        VaultSecretProvider provider = new VaultSecretProvider(address, "token", Map.of(
                "jwt-secret", "secret/data/admin/jwt",
                "absent", "secret/data/admin/missing"));

        assertEquals(Optional.of("real-secret"), provider.get("jwt-secret"));
        assertTrue(provider.get("absent").isEmpty());
        assertTrue(provider.get("unmapped").isEmpty());
    }

    @Test
    void failsFastWhenVaultUnavailable() {
        VaultSecretProvider provider = new VaultSecretProvider(address, "token",
                Map.of("jwt-secret", "secret/data/admin/err"));
        assertThrows(IllegalStateException.class, () -> provider.get("jwt-secret"));
    }
}

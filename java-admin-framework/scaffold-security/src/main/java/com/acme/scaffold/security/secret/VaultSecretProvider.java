package com.acme.scaffold.security.secret;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;

import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import lombok.extern.slf4j.Slf4j;

/**
 * HashiCorp Vault 密钥源（KV v2）。零 Spring Cloud Vault 依赖，使用 JDK 内置 HttpClient。
 *
 * <p>约定：逻辑键（如 {@code jwt-secret}）经 {@code paths} 映射为 Vault 路径（如 {@code secret/data/admin/jwt}）；
 * 该路径下以 {@code value} 字段存放密钥原文（即 {@code data.data.value}）。
 * 逻辑键不存在（404 / 无 value 字段）返回 {@link Optional#empty()}；
 * Vault 不可用、超时、鉴权失败或响应损坏则抛 {@link IllegalStateException} 让启动 fail-fast，
 * 避免静默回落为进程内随机 JWT 密钥导致存量 token 全站 401 与多实例密钥漂移。
 */
@Slf4j
public class VaultSecretProvider implements SecretProvider {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private final String address;
    private final String token;
    private final Map<String, String> paths;
    private final HttpClient httpClient;

    public VaultSecretProvider(String address, String token, Map<String, String> paths) {
        this.address = address;
        this.token = token;
        this.paths = paths;
        this.httpClient = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    }

    @Override
    public Optional<String> get(String logicalKey) {
        String path = paths.get(logicalKey);
        if (path == null) {
            return Optional.empty();
        }
        try {
            HttpRequest req = HttpRequest.newBuilder()
                    .uri(URI.create(address.replaceAll("/+$", "") + "/v1/" + path))
                    .timeout(Duration.ofSeconds(2))
                    .header("X-Vault-Token", token)
                    .GET()
                    .build();
            HttpResponse<String> resp = httpClient.send(req, HttpResponse.BodyHandlers.ofString());
            int status = resp.statusCode();
            if (status == 404) {
                log.debug("Vault 逻辑键不存在（path={}）", path);
                return Optional.empty();
            }
            if (status != 200) {
                throw new IllegalStateException("Vault 密钥获取失败（path=" + path + "，HTTP " + status + "）");
            }
            JsonNode root = MAPPER.readTree(resp.body());
            JsonNode data = root.path("data").path("data");
            if (data.hasNonNull("value") && !data.get("value").asText().isBlank()) {
                return Optional.of(data.get("value").asText());
            }
            return Optional.empty();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("Vault 密钥获取被中断（path=" + path + "）", e);
        } catch (IllegalStateException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException("Vault 密钥获取异常（path=" + path + "）：" + e.getMessage(), e);
        }
    }
}

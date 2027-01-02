package com.acme.scaffold.security.secret;

import com.acme.scaffold.security.jwt.JwtProperties;
import jakarta.annotation.PostConstruct;
import lombok.extern.slf4j.Slf4j;
import org.springframework.util.StringUtils;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;

/**
 * 外部密钥引导：在 vault 模式下，于应用启动早期从 Vault 解析 JWT 密钥并写入 {@link JwtProperties}，
 * 使后续 {@code JwtDecoderConfig} 构建解码器时使用真实密钥（而非随机临时密钥）。
 *
 * <p>默认 provider=local：本方法为空操作，不接入任何外部密钥库，行为完全向后兼容。
 * 通过 {@code JwtDecoderConfig.jwtDecoder()} 上的 {@code @DependsOn("secretBootstrap")} 保证
 * 密钥解析先于解码器构建完成。
 */
@Slf4j
@Configuration
@EnableConfigurationProperties(SecretProperties.class)
public class SecretBootstrap {

    private final SecretProperties props;
    private final JwtProperties jwtProperties;

    public SecretBootstrap(SecretProperties props, JwtProperties jwtProperties) {
        this.props = props;
        this.jwtProperties = jwtProperties;
    }

    @PostConstruct
    public void resolveExternalSecrets() {
        if (!"vault".equalsIgnoreCase(props.getProvider())) {
            log.debug("secret.provider={}，使用本地密钥源（默认），不接入外部密钥库", props.getProvider());
            return;
        }
        SecretProvider provider = new VaultSecretProvider(
                props.getVault().getAddress(),
                props.getVault().getToken(),
                props.getVault().getPaths());
        SecretResolver.resolveJwtSecrets(provider, jwtProperties);
        // fail-fast：vault 模式下未解析到真实 JWT 密钥时不得继续启动，
        // 否则 JwtProperties.resolveSigningKey 会生成随机临时密钥，造成全站 401 与多实例登录态漂移
        if (!StringUtils.hasText(jwtProperties.getJwtSecret())) {
            throw new IllegalStateException(
                    "secret.provider=vault 但未能从 Vault 解析 jwt-secret（jwt-secret 逻辑键缺失或 JWT_SECRET 未配置），"
                            + "拒绝降级为随机临时 JWT 密钥启动");
        }
        log.info("已从 Vault({}) 解析 JWT 密钥源", props.getVault().getAddress());
    }
}

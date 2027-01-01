package com.acme.scaffold.security.jwt;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.DependsOn;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;


/**
 * JWT 解码配置：构建「当前生效密钥」解码器，若存在上一版本密钥则封装为轮换解码器，
 * 使旧密钥签发的 token 在轮换过渡期仍可校验。
 */
@Configuration(proxyBeanMethods = false)
public class JwtDecoderConfig {

    @Bean
    @DependsOn("secretBootstrap")
    public JwtDecoder jwtDecoder(JwtKeyRotationService rotation, JwtProperties properties) {
        NimbusJwtDecoder active = NimbusJwtDecoder.withSecretKey(rotation.activeKey()).build();
        JwtClaimValidators.apply(active, properties.getIssuer(), properties.getAudience());
        NimbusJwtDecoder previous = rotation.previousKey().map(prevKey -> {
            NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(prevKey).build();
            JwtClaimValidators.apply(decoder, properties.getIssuer(), properties.getAudience());
            return decoder;
        }).orElse(null);
        return previous == null ? new RotatingJwtDecoder(active) : new RotatingJwtDecoder(active, previous);
    }
}

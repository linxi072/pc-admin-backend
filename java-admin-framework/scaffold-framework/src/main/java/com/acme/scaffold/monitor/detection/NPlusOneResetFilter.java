package com.acme.scaffold.monitor.detection;

import jakarta.servlet.Filter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.ServletResponse;
import java.io.IOException;
import lombok.RequiredArgsConstructor;

import org.springframework.stereotype.Component;

/**
 * 请求级 N+1 探测状态清理：在每个请求进入时重置 {@link NPlusOneProbe} 的线程局部计数，
 * 确保探测仅跨「单个请求」累计，避免线程池复用导致的计数跨请求串台。
 *
 * <p>作为 Spring Bean 的 {@link Filter} 会被自动注册为全局过滤器（对所有请求生效）。
 */
@Component
@RequiredArgsConstructor
public class NPlusOneResetFilter implements Filter {

    private final NPlusOneProbe probe;

    @Override
    public void doFilter(ServletRequest request, ServletResponse response, FilterChain chain)
            throws IOException, ServletException {
        probe.reset();
        try {
            chain.doFilter(request, response);
        } finally {
            // 请求结束后清理线程局部状态，防止工作线程复用/异步任务累计到上一请求的 SQL 指纹
            probe.reset();
        }
    }
}

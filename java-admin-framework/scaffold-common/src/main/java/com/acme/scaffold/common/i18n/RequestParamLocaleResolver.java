package com.acme.scaffold.common.i18n;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Locale;
import org.springframework.util.StringUtils;
import org.springframework.web.servlet.LocaleResolver;

/**
 * 无状态请求级语言解析器：按请求参数（默认 {@code lang}）解析，不创建 HttpSession / Cookie。
 *
 * <p>前端为每个 API 请求携带 {@code ?lang=zh_CN}；原 {@code SessionLocaleResolver}
 * 在 {@code LocaleChangeInterceptor.setLocale} 时会调用 {@code request.getSession(true)}，
 * 使声明为 {@code STATELESS} 的 JWT 接口每请求都产生服务端会话与 JSESSIONID。
 * 本解析器每次请求直接从参数读取语言，{@link #setLocale} 为空操作，保持真正无状态。</p>
 */
public class RequestParamLocaleResolver implements LocaleResolver {

    private final String paramName;
    private final Locale defaultLocale;

    public RequestParamLocaleResolver(String paramName, Locale defaultLocale) {
        this.paramName = StringUtils.hasText(paramName) ? paramName : "lang";
        this.defaultLocale = defaultLocale == null ? Locale.SIMPLIFIED_CHINESE : defaultLocale;
    }

    @Override
    public Locale resolveLocale(HttpServletRequest request) {
        String value = request.getParameter(paramName);
        return StringUtils.hasText(value) ? I18nConfig.parseLocale(value) : defaultLocale;
    }

    @Override
    public void setLocale(HttpServletRequest request, HttpServletResponse response, Locale locale) {
        // 无状态：语言随请求参数即时生效，不落 Session 或 Cookie
    }
}

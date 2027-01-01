package com.acme.scaffold.common.exception;

import com.acme.scaffold.common.api.Result;
import com.acme.scaffold.common.error.CommonErrorCode;
import com.acme.scaffold.common.error.ErrorCode;
import com.acme.scaffold.common.i18n.I18nService;
import com.acme.scaffold.common.web.ServletPaths;
import jakarta.servlet.http.HttpServletRequest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.AuthenticationException;
import org.springframework.validation.FieldError;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingServletRequestParameterException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;
import org.springframework.web.multipart.MultipartException;
import org.springframework.web.servlet.resource.NoResourceFoundException;

/**
 * 全局异常映射：将异常转换为统一响应体，敏感细节只进日志不回传客户端。
 */
@Slf4j
@RestControllerAdvice
public class GlobalExceptionHandler {

    private final I18nService i18n;

    public GlobalExceptionHandler(I18nService i18n) {
        this.i18n = i18n;
    }

    @ExceptionHandler(MethodArgumentNotValidException.class)
    public ResponseEntity<Result<Map<String, String>>> handleValidation(MethodArgumentNotValidException ex) {
        Map<String, String> fieldErrors = new LinkedHashMap<>();
        ex.getBindingResult().getAllErrors().forEach(error -> {
            String field = error instanceof FieldError fe ? fe.getField() : error.getObjectName();
            fieldErrors.put(field, error.getDefaultMessage());
        });
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(),
                        i18n.getMessage("error.validation"), fieldErrors));
    }

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<Result<Void>> handleBusiness(BusinessException ex) {
        ErrorCode ec = ex.getErrorCode();
        // 默认构造的业务异常经资源束键化（messageKey 非空）按请求语言解析；自定义消息原样透传。
        String message = ex.getMessageKey() != null
                ? i18n.getMessage(ex.getMessageKey())
                : ex.getMessage();
        if (ec.httpStatus() >= 500) {
            log.error("业务异常(服务端): code={} msg={}", ec.code(), ex.getMessage(), ex);
        } else {
            log.warn("业务异常: code={} msg={}", ec.code(), ex.getMessage());
        }
        return ResponseEntity.status(ec.httpStatus())
                .body(Result.error(ec.code(), message));
    }

    @ExceptionHandler(AuthenticationException.class)
    public ResponseEntity<Result<Void>> handleAuth(AuthenticationException ex) {
        log.debug("认证失败: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.UNAUTHORIZED)
                .body(Result.error(CommonErrorCode.UNAUTHORIZED.code(), i18n.getMessage("error.unauthorized")));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Result<Void>> handleAccessDenied(AccessDeniedException ex) {
        log.info("鉴权拒绝: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(Result.error(CommonErrorCode.FORBIDDEN.code(), i18n.getMessage("error.forbidden")));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Result<Void>> handleConflict(DataIntegrityViolationException ex) {
        log.warn("数据完整性冲突: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Result.error(CommonErrorCode.CONFLICT.code(), i18n.getMessage("error.conflict")));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Result<Void>> handleNotFound(NoResourceFoundException ex, HttpServletRequest request) {
        // 剥离可配置 context-path，确保带部署前缀的禁用特性路径仍能命中白名单
        String path = ServletPaths.withinApplication(request);
        // D6：特性开关关闭时相关控制器不注册，菜单链接命中 404。
        // 识别禁用特性路径，返回明确的「功能未启用」包络，而非裸 404。
        if (path != null && (path.startsWith("/api/system/chaos")
                || path.startsWith("/api/system/config-center"))) {
            return ResponseEntity.status(HttpStatus.NOT_FOUND)
                    .body(Result.error(CommonErrorCode.FEATURE_DISABLED.code(),
                            CommonErrorCode.FEATURE_DISABLED.message()));
        }
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(Result.error(CommonErrorCode.NOT_FOUND.code(), i18n.getMessage("error.not_found")));
    }

    @ExceptionHandler(MissingServletRequestParameterException.class)
    public ResponseEntity<Result<Void>> handleMissingParameter(MissingServletRequestParameterException ex) {
        // D4：下钻等端点必填参数缺失时，Spring 抛 MissingServletRequestParameterException，
        // 未处理会返回裸 400。统一包络为校验失败，提示缺失参数名。
        log.debug("缺少必填请求参数: {}", ex.getParameterName());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(),
                        "缺少必填请求参数: " + ex.getParameterName()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<Result<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(Result.error("COMMON_405", i18n.getMessage("error.method_not_allowed")));
    }

    @ExceptionHandler(HttpMessageNotReadableException.class)
    public ResponseEntity<Result<Void>> handleUnreadable(HttpMessageNotReadableException ex) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(), i18n.getMessage("error.unreadable")));
    }

    /**
     * 文件上传请求不合法（D2）：请求未声明 multipart/form-data、缺少同名 part，或超出上传体积上限。
     *
     * <p>此前无此映射，异常落到兜底 handler 变 500「系统内部错误」——而这类请求是典型的调用方
     * 用法错误，控制器内的 {@code file.isEmpty()} 校验根本没机会执行。统一按 400 返回可自解释的文案。
     * {@code MaxUploadSizeExceededException} 同为本类子类，一并归入 400（提示文件过大）。
     */
    @ExceptionHandler(MultipartException.class)
    public ResponseEntity<Result<Void>> handleMultipart(MultipartException ex) {
        log.warn("文件上传请求不合法: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(), i18n.getMessage("error.multipart")));
    }

    /**
     * 请求参数类型不匹配（D3）：如路径变量 {@code /messages/abc/read} 的 {@code abc} 无法转为 Long。
     *
     * <p>此前无此映射，异常落到兜底 handler 变 500，掩盖了「参数用错」这一调用方错误。
     * 现按 400 返回，并在文案中带上参数名与期望类型，便于前端定位。
     */
    @ExceptionHandler(MethodArgumentTypeMismatchException.class)
    public ResponseEntity<Result<Void>> handleTypeMismatch(MethodArgumentTypeMismatchException ex) {
        String expected = ex.getRequiredType() == null ? "-" : ex.getRequiredType().getSimpleName();
        log.warn("请求参数类型不匹配: name={} value={} expected={}", ex.getName(), ex.getValue(), expected);
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(),
                        i18n.getMessage("error.argument_type", ex.getName(), expected)));
    }

    /**
     * 领域/工具层参数非法（D5）：如游标非法、上传文件结构损坏、生成参数越界等。
     * 此前无此映射，调用方错误会落到兜底 handler 变 500「系统内部错误」；
     * 现归一为 400，异常明细只写服务端日志，不把内部实现细节回传客户端。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Result<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        log.warn("请求参数非法: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Result.error(CommonErrorCode.VALIDATION_ERROR.code(), i18n.getMessage("error.validation")));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<Result<Void>> handleUnexpected(Exception ex, HttpServletRequest request) {
        String traceId = org.slf4j.MDC.get("traceId");
        log.error("未预期异常 traceId={} path={}", traceId, request.getRequestURI(), ex);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(Result.error(CommonErrorCode.INTERNAL_ERROR.code(), i18n.getMessage("error.internal")));
    }

    @ExceptionHandler(TimeoutException.class)
    public ResponseEntity<Result<Void>> handleTimeout(TimeoutException ex) {
        log.warn("请求超时: {}", ex.getMessage());
        return ResponseEntity.status(HttpStatus.GATEWAY_TIMEOUT)
                .body(Result.error(CommonErrorCode.GATEWAY_TIMEOUT.code(), i18n.getMessage("error.gateway_timeout")));
    }
}

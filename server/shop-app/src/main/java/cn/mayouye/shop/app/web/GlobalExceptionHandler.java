package cn.mayouye.shop.app.web;

import cn.mayouye.shop.common.ApiResult;
import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import jakarta.validation.ConstraintViolationException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.HttpRequestMethodNotSupportedException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.servlet.resource.NoResourceFoundException;
import org.springframework.web.servlet.NoHandlerFoundException;
import org.springframework.web.multipart.MaxUploadSizeExceededException;

@RestControllerAdvice
public class GlobalExceptionHandler {
    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BusinessException.class)
    public ResponseEntity<ApiResult<Void>> handleBusiness(BusinessException ex) {
        ErrorCode ec = ex.errorCode();
        return ResponseEntity.status(ec.httpStatus()).body(ApiResult.error(ec.code(), ex.getMessage(), TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler({MethodArgumentNotValidException.class, ConstraintViolationException.class, HttpMessageNotReadableException.class, MissingRequestHeaderException.class})
    public ResponseEntity<ApiResult<Void>> handleValidation(Exception ex) {
        return ResponseEntity.badRequest().body(ApiResult.error(ErrorCode.INVALID_PARAM.code(), ErrorCode.INVALID_PARAM.defaultMessage(), TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<ApiResult<Void>> handleIllegalArgument(IllegalArgumentException ex) {
        return ResponseEntity.badRequest().body(ApiResult.error(ErrorCode.INVALID_PARAM.code(), ex.getMessage(), TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(MaxUploadSizeExceededException.class)
    public ResponseEntity<ApiResult<Void>> handleMaxUploadSize(MaxUploadSizeExceededException ex) {
        return ResponseEntity.badRequest().body(ApiResult.error(
                ErrorCode.INVALID_FILE.code(), ErrorCode.INVALID_FILE.defaultMessage(), TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler({NoResourceFoundException.class, NoHandlerFoundException.class})
    public ResponseEntity<ApiResult<Void>> handleNotFound(Exception ex) {
        log.debug("Unknown interface or resource, traceId={}, type={}",
                TraceIdFilter.currentTraceId(), ex.getClass().getSimpleName());
        return ResponseEntity.status(404).body(ApiResult.error(404, "接口或资源不存在", TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(HttpRequestMethodNotSupportedException.class)
    public ResponseEntity<ApiResult<Void>> handleMethodNotSupported(HttpRequestMethodNotSupportedException ex) {
        log.debug("Unsupported HTTP method, traceId={}, method={}",
                TraceIdFilter.currentTraceId(), ex.getMethod());
        return ResponseEntity.status(405).body(ApiResult.error(405, "请求方法不支持", TraceIdFilter.currentTraceId()));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<ApiResult<Void>> handleUnexpected(Exception ex) {
        log.error("Unhandled exception, traceId={}", TraceIdFilter.currentTraceId(), ex);
        return ResponseEntity.internalServerError().body(ApiResult.error(ErrorCode.INTERNAL_ERROR, TraceIdFilter.currentTraceId()));
    }
}

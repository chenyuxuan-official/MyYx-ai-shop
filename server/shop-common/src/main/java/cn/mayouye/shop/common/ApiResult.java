package cn.mayouye.shop.common;

import java.time.Instant;

/**
 * 标准 API 响应封装（严格对齐《API 接口设计稿 v0.3》第 2.1 节）。
 */
public record ApiResult<T>(
        int code,
        String message,
        T data,
        String traceId,
        Instant timestamp) {

    public static <T> ApiResult<T> ok(T data, String traceId) {
        return new ApiResult<>(0, "操作成功", data, traceId == null ? "" : traceId, Instant.now());
    }

    public static ApiResult<Void> ok(String traceId) {
        return ok(null, traceId);
    }

    public static <T> ApiResult<T> error(int code, String message, String traceId) {
        return new ApiResult<>(code, message, null, traceId == null ? "" : traceId, Instant.now());
    }

    public static <T> ApiResult<T> error(ErrorCode errorCode, String traceId) {
        return error(errorCode.code(), errorCode.defaultMessage(), traceId);
    }
}

package cn.mayouye.shop.common;

/**
 * 业务错误码枚举（严格对齐《API 接口设计稿 v0.3》第 3.2 节）。
 */
public enum ErrorCode {
    INVALID_PARAM(10001, 400, "参数校验失败"),
    TOO_MANY_REQUESTS(10002, 429, "请求过于频繁或处于冷却中"),
    INVALID_FILE(10003, 400, "文件类型或大小非法"),
    INVALID_VERIFY_CODE(10004, 400, "验证码无效或已过期"),

    ADMIN_BAD_CREDENTIALS(20001, 401, "账号或密码错误"),
    ADMIN_TOTP_REQUIRED(20002, 403, "需要验证 TOTP"),
    ADMIN_SESSION_INVALID(20003, 401, "会话已失效"),
    ADMIN_LOGIN_LOCKED(20004, 429, "登录失败超限锁定"),

    PRODUCT_OFF_SALE(30001, 400, "商品、分类或规格已下架"),
    METHOD_UNAVAILABLE(30002, 400, "发货方式或支付方式不可用"),
    OUT_OF_STOCK(30003, 409, "商品已售罄"),
    MUST_READ_REQUIRED(30004, 400, "须先勾选购买须知"),

    ORDER_NOT_FOUND(40001, 404, "订单不存在或无权访问"),
    ORDER_EXPIRED(40002, 409, "订单已超时关闭"),
    INVALID_ORDER_STATE(40003, 409, "订单状态不允许此操作"),
    TOO_MANY_OPEN_ORDERS(40004, 429, "未完成订单过多"),
    ORDER_TOKEN_INVALID(40005, 401, "订单访问凭证无效或已过期"),
    QUANTITY_LIMITED_TO_ONE(40006, 400, "首版单笔数量仅限 1"),
    IDEMPOTENCY_CONFLICT(40007, 409, "幂等键冲突或已被其他订单占用"),

    PAYMENT_CHANNEL_UNAVAILABLE(50001, 400, "支付渠道不可用"),
    PAYMENT_AMOUNT_MISMATCH(50002, 409, "支付金额不一致"),
    PAYMENT_RESULT_UNKNOWN(50003, 409, "支付结果待核对"),
    DUPLICATE_PAYMENT_CALLBACK(50004, 409, "重复支付回调"),

    FULFILLMENT_FAILED(60001, 500, "发货失败"),
    WORK_ORDER_NOT_FOUND(60002, 404, "人工工单不存在"),
    FULFILLMENT_OUT_OF_STOCK(60003, 409, "库存不足待补发"),

    REFUND_CONFIRM_REQUIRED(70001, 409, "退款需要二次确认"),
    REFUND_PROCESSING(70002, 409, "退款处理中"),
    REFUND_FAILED(70003, 500, "退款失败"),
    REFUND_HIGH_RISK_REVIEW(70004, 409, "卡密已展示或已邮件送达须人工售后复核"),

    INTERNAL_ERROR(90000, 500, "系统内部异常");

    private final int code;
    private final int httpStatus;
    private final String defaultMessage;

    ErrorCode(int code, int httpStatus, String defaultMessage) {
        this.code = code;
        this.httpStatus = httpStatus;
        this.defaultMessage = defaultMessage;
    }

    public int code() {
        return code;
    }

    public int httpStatus() {
        return httpStatus;
    }

    public String defaultMessage() {
        return defaultMessage;
    }
}

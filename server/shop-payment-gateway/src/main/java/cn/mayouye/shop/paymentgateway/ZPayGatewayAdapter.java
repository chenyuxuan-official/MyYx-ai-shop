package cn.mayouye.shop.paymentgateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * ZPay 支付宝聚合支付适配器（严格遵循《ZPAY-INTEGRATION-SPEC.md》全部安全与协议红线）。
 * 严禁照抄官方 java.zip 示例。
 */
public final class ZPayGatewayAdapter implements PaymentGatewayAdapter {

    private static final Pattern PAYMENT_NO_PATTERN = Pattern.compile("^\\d{24}$");
    private static final Pattern FORBIDDEN_SUBJECT_CHARS = Pattern.compile("[&=<>\"]|'");
    private static final Pattern KEY_QUERY_REDACT = Pattern.compile("(?i)(key=)[^&\\s]+");
    private static final DateTimeFormatter PAYMENT_NO_TS =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ZPAY_ENDTIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final ZPayConfig config;

    public ZPayGatewayAdapter(ZPayConfig config) {
        if (config == null) {
            throw new IllegalArgumentException("ZPayConfig must not be null");
        }
        this.config = config;
    }

    @Override
    public String providerCode() {
        return "ZPAY";
    }

    /**
     * 生成 24 位纯数字商户支付流水号（yyyyMMddHHmmss UTC + 10 位安全随机数字），
     * 严格满足 ZPay out_trade_no <= 32 位且兼容 Num 纯数字约束。
     */
    public static String generatePaymentNo() {
        String ts = PAYMENT_NO_TS.format(Instant.now());
        long rand = SECURE_RANDOM.nextLong(0L, 10_000_000_000L);
        return ts + String.format("%010d", rand);
    }

    @Override
    public PaymentCreateResult createPayment(PaymentRequest request) {
        validateCreateRequest(request);
        String sanitizedSubject = sanitizeSubject(request.subject());
        String moneyStr = request.amount().setScale(2, RoundingMode.HALF_UP).toPlainString();

        Map<String, String> params = new LinkedHashMap<>();
        params.put("pid", config.pid());
        params.put("type", resolvePayType(request.subChannel()));
        params.put("out_trade_no", request.paymentNo());
        params.put("notify_url", request.notifyUrl());
        params.put("return_url", request.returnUrl());
        params.put("name", sanitizedSubject);
        params.put("money", moneyStr);
        if (config.cid() != null && !config.cid().isBlank()) {
            params.put("cid", config.cid().trim());
        }
        if (request.extraParam() != null && !request.extraParam().isBlank()) {
            params.put("param", request.extraParam().trim());
        }

        String sign = sign(params, config.key());
        params.put("sign", sign);
        params.put("sign_type", "MD5");

        return new PaymentCreateResult(
                request.paymentNo(),
                providerCode(),
                config.checkoutMode(),
                config.gatewayBaseUrl() + "/submit.php",
                Collections.unmodifiableMap(params));
    }

    @Override
    public PaymentQuery query(String paymentNo) {
        // 真实外网 HTTP 查单将在 M3 真单联调阶段接入（事务外调用，且强脱敏 key=***）
        return new PaymentQuery(
                paymentNo, null, false, false, null, null, "LIVE_HTTP_QUERY_NOT_ENABLED_IN_DAY0");
    }

    /**
     * 解析 ZPay api.php?act=order 响应：
     * 1. code 兼容整数 1 与字符串 "1" / "error"；
     * 2. status 兼容整数/字符串 1（已支付）与 0（未支付）；
     * 3. endtime 按 Asia/Shanghai 解析并转为 UTC Instant。
     */
    public PaymentQuery parseQueryResponse(String expectedPaymentNo, String responseJson) {
        try {
            JsonNode root = OBJECT_MAPPER.readTree(responseJson);
            String codeText = root.path("code").asText("");
            String msg = root.path("msg").asText("");
            if (!"1".equals(codeText)) {
                return new PaymentQuery(expectedPaymentNo, null, false, false, null, null, msg);
            }

            String respPid = root.path("pid").asText("");
            if (!config.pid().equals(respPid)) {
                return new PaymentQuery(
                        expectedPaymentNo, null, false, false, null, null, "PID_MISMATCH");
            }

            String outTradeNo = root.path("out_trade_no").asText("");
            if (!expectedPaymentNo.equals(outTradeNo)) {
                return new PaymentQuery(
                        expectedPaymentNo, null, false, false, null, null, "OUT_TRADE_NO_MISMATCH");
            }

            String statusText = root.path("status").asText("0");
            boolean paid = "1".equals(statusText);
            String tradeNo = root.path("trade_no").asText(null);
            String moneyText = root.path("money").asText("");
            BigDecimal paidAmount = moneyText.isBlank() ? null : new BigDecimal(moneyText);

            Instant paidAtUtc = null;
            String endTimeText = root.path("endtime").asText("");
            if (paid && !endTimeText.isBlank()) {
                LocalDateTime local = LocalDateTime.parse(endTimeText.trim(), ZPAY_ENDTIME_FORMAT);
                paidAtUtc = local.atZone(SHANGHAI_ZONE).toInstant();
            }

            return new PaymentQuery(
                    outTradeNo, tradeNo, true, paid, paidAmount, paidAtUtc, msg);
        } catch (Exception e) {
            throw new IllegalStateException(
                    "Failed to parse ZPay query response: " + redactSensitiveText(e.getMessage()), e);
        }
    }

    /**
     * 原路退款护栏（遵循 ZPAY-INTEGRATION-SPEC.md 第 2.6 节）：
     * 1. 强制全额退款校验；
     * 2. originalRefundEnabled 默认 false 时自动降级 OFFLINE_RECORD 人工登记；
     * 3. 开启原路退款时严禁自动 HTTP 重试。
     */
    @Override
    public RefundResult refund(String paymentNo, BigDecimal expectedPaidAmount, BigDecimal refundAmount) {
        if (expectedPaidAmount == null || refundAmount == null
                || expectedPaidAmount.compareTo(refundAmount) != 0) {
            throw new IllegalArgumentException("ZPay v1 refund requires full order amount match");
        }
        if (!config.originalRefundEnabled()) {
            return new RefundResult(
                    "OFFLINE_RECORD",
                    "PENDING_MANUAL",
                    false,
                    "originalRefundEnabled=false, downgraded to OFFLINE_RECORD");
        }
        return new RefundResult(
                "GATEWAY_ORIGINAL",
                "PROCESSING",
                false,
                "Gateway refund ready for M3 live integration (no automatic HTTP retry)");
    }

    /**
     * ZPay MD5 签名：ASCII 键升序、排除 sign/sign_type 与空值、不做 URL 编码、直接拼接 KEY、UTF-8 32 位小写。
     */
    public static String sign(Map<String, String> input, String key) {
        if (input == null || key == null || key.isBlank()) {
            throw new IllegalArgumentException("input and key must not be null/blank");
        }
        TreeMap<String, String> sorted = new TreeMap<>();
        for (Map.Entry<String, String> entry : input.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue();
            if (k == null || v == null || v.isEmpty()) {
                continue;
            }
            if ("sign".equals(k) || "sign_type".equals(k)) {
                continue;
            }
            sorted.put(k, v);
        }

        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : sorted.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(entry.getKey()).append('=').append(entry.getValue());
        }
        sb.append(key);

        try {
            MessageDigest md = MessageDigest.getInstance("MD5");
            byte[] digest = md.digest(sb.toString().getBytes(StandardCharsets.UTF_8));
            return HexFormat.of().formatHex(digest);
        } catch (Exception e) {
            throw new IllegalStateException("MD5 algorithm unavailable", e);
        }
    }

    /**
     * 仅校验异步回调签名、商户号与交易状态（不校金额），用于区分伪造签名与真实网关金额不符。
     */
    public boolean verifyCallbackSignatureAndStatus(Map<String, String> params) {
        if (params == null) {
            return false;
        }
        if (!"MD5".equalsIgnoreCase(params.getOrDefault("sign_type", ""))) {
            return false;
        }
        String actualSign = params.getOrDefault("sign", "");
        if (actualSign.length() != 32) {
            return false;
        }
        String expectedSign = sign(params, config.key());
        boolean signMatch = MessageDigest.isEqual(
                expectedSign.getBytes(StandardCharsets.UTF_8),
                actualSign.toLowerCase(Locale.ROOT).getBytes(StandardCharsets.UTF_8));
        if (!signMatch) {
            return false;
        }
        if (!config.pid().equals(params.getOrDefault("pid", ""))) {
            return false;
        }
        return "TRADE_SUCCESS".equals(params.getOrDefault("trade_status", ""));
    }

    /**
     * 异步回调强校验链：sign_type=MD5 + 常量时间验签 + pid 一致 + trade_status=TRADE_SUCCESS + BigDecimal 金额一致。
     */
    public boolean verifyCallback(Map<String, String> params, BigDecimal expectedAmount) {
        if (expectedAmount == null || !verifyCallbackSignatureAndStatus(params)) {
            return false;
        }
        String moneyStr = params.get("money");
        if (moneyStr == null || moneyStr.isBlank()) {
            return false;
        }
        try {
            return new BigDecimal(moneyStr.trim()).compareTo(expectedAmount) == 0;
        } catch (NumberFormatException e) {
            return false;
        }
    }

    /**
     * 强制脱敏 URL 或异常消息中的 key=... 参数，防止主动查单密钥泄露进日志。
     */
    public static String redactSensitiveText(String text) {
        if (text == null) {
            return "";
        }
        return KEY_QUERY_REDACT.matcher(text).replaceAll("$1***");
    }

    public static String sanitizeSubject(String rawSubject) {
        if (rawSubject == null || rawSubject.isBlank()) {
            throw new IllegalArgumentException("ZPay subject must not be blank");
        }
        String cleaned = FORBIDDEN_SUBJECT_CHARS.matcher(rawSubject.trim()).replaceAll(" ").trim();
        if (cleaned.isEmpty()) {
            throw new IllegalArgumentException("ZPay subject empty after sanitization");
        }
        return cleaned.length() > 60 ? cleaned.substring(0, 60) : cleaned;
    }

    private void validateCreateRequest(PaymentRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("PaymentRequest must not be null");
        }
        if (request.paymentNo() == null || !PAYMENT_NO_PATTERN.matcher(request.paymentNo()).matches()) {
            throw new IllegalArgumentException("out_trade_no must be 24 numeric digits");
        }
        if (request.amount() == null || request.amount().compareTo(BigDecimal.ZERO) <= 0) {
            throw new IllegalArgumentException("amount must be positive");
        }
        if (request.notifyUrl() == null || !request.notifyUrl().startsWith("https://")
                || request.notifyUrl().contains("?")) {
            throw new IllegalArgumentException("notify_url must be https:// without query parameters");
        }
        if (request.returnUrl() == null || !request.returnUrl().startsWith("https://")
                || request.returnUrl().contains("?")) {
            throw new IllegalArgumentException("return_url must be https:// without query parameters");
        }
    }

    private String resolvePayType(String subChannel) {
        if (subChannel == null || subChannel.isBlank() || "ALIPAY".equalsIgnoreCase(subChannel)) {
            return "alipay";
        }
        if ("WECHAT".equalsIgnoreCase(subChannel) || "WXPAY".equalsIgnoreCase(subChannel)) {
            return "wxpay";
        }
        throw new IllegalArgumentException("Unsupported ZPay subChannel: " + subChannel);
    }
}

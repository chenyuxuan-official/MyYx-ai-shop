package cn.mayouye.shop.paymentgateway;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.time.Duration;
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
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ZPay 支付宝聚合支付适配器（严格遵循《ZPAY-INTEGRATION-SPEC.md》全部安全与协议红线）。
 * 严禁照抄官方 java.zip 示例。
 */
public final class ZPayGatewayAdapter implements PaymentGatewayAdapter {

    private static final Logger log = LoggerFactory.getLogger(ZPayGatewayAdapter.class);

    private static final Pattern PAYMENT_NO_PATTERN = Pattern.compile("^\\d{24}$");
    private static final Pattern FORBIDDEN_SUBJECT_CHARS = Pattern.compile("[&=<>\"]|'");
    private static final Pattern KEY_QUERY_REDACT = Pattern.compile("(?i)(key=)[^&\\s\"']+");
    private static final Pattern SIGN_QUERY_REDACT = Pattern.compile("(?i)(sign=)[^&\\s\"']+");
    private static final Pattern ORDER_NOT_FOUND_PATTERN =
            Pattern.compile("(?i).*?(不存在|not[ _-]?found|not[ _-]?exist).*");
    private static final DateTimeFormatter PAYMENT_NO_TS =
            DateTimeFormatter.ofPattern("yyyyMMddHHmmss").withZone(ZoneOffset.UTC);
    private static final DateTimeFormatter ZPAY_ENDTIME_FORMAT =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");
    private static final ZoneId SHANGHAI_ZONE = ZoneId.of("Asia/Shanghai");
    private static final SecureRandom SECURE_RANDOM = new SecureRandom();
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    private static final Duration DEFAULT_CONNECT_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration DEFAULT_REQUEST_TIMEOUT = Duration.ofSeconds(10);

    private final ZPayConfig config;
    private final HttpClient httpClient;
    private final String endpointBaseUrl;
    private final Duration requestTimeout;

    public ZPayGatewayAdapter(ZPayConfig config) {
        this(
                config,
                HttpClient.newBuilder().connectTimeout(DEFAULT_CONNECT_TIMEOUT).build(),
                config == null ? null : config.gatewayBaseUrl(),
                DEFAULT_REQUEST_TIMEOUT);
    }

    ZPayGatewayAdapter(
            ZPayConfig config,
            HttpClient httpClient,
            String endpointBaseUrlOverride,
            Duration requestTimeout) {
        if (config == null) {
            throw new IllegalArgumentException("ZPayConfig must not be null");
        }
        this.config = config;
        this.httpClient = httpClient == null
                ? HttpClient.newBuilder().connectTimeout(DEFAULT_CONNECT_TIMEOUT).build()
                : httpClient;
        String base = (endpointBaseUrlOverride == null || endpointBaseUrlOverride.isBlank())
                ? config.gatewayBaseUrl()
                : endpointBaseUrlOverride.trim();
        while (base.endsWith("/")) {
            base = base.substring(0, base.length() - 1);
        }
        this.endpointBaseUrl = base;
        this.requestTimeout = requestTimeout == null ? DEFAULT_REQUEST_TIMEOUT : requestTimeout;
    }

    @Override
    public String providerCode() {
        return "ZPAY";
    }

    public ZPayConfig config() {
        return config;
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
        if ("MAPI".equalsIgnoreCase(config.checkoutMode())) {
            return createMapiPayment(request);
        }
        return createSubmitPostPayment(request);
    }

    private PaymentCreateResult createSubmitPostPayment(PaymentRequest request) {
        Map<String, String> params = buildBaseCheckoutParams(request, false);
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

    private PaymentCreateResult createMapiPayment(PaymentRequest request) {
        Map<String, String> params = buildBaseCheckoutParams(request, true);
        String sign = sign(params, config.key());
        params.put("sign", sign);
        params.put("sign_type", "MD5");

        String formBody = encodeForm(params);
        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(endpointBaseUrl + "/mapi.php"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("Accept", "*/*")
                    .POST(HttpRequest.BodyPublishers.ofString(formBody, StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new PaymentGatewayException("ZPay mapi.php HTTP " + response.statusCode(), null, "ZPAY",
                        response.statusCode() >= 500
                                ? PaymentGatewayException.ErrorCategory.TIMEOUT_OR_NETWORK
                                : PaymentGatewayException.ErrorCategory.CHANNEL_REJECTED,
                        "HTTP_" + response.statusCode());
            }
            // P0 实测约束（T-27）：ZPay 4 个端点均返回 Content-Type: text/html; charset=utf-8，必须按 String 读取后手动 readTree 解析
            JsonNode root = parseZPayJsonObject(response.body());
            String codeText = root.path("code").asText("");
            if (!"1".equals(codeText)) {
                String msg = redact(root.path("msg").asText("ZPay mapi error"));
                throw gatewayFailure(request.paymentNo(), response.statusCode(), root, msg);
            }
            String payUrl = firstNonBlank(
                    root.path("payurl").asText(""),
                    root.path("qrcode").asText(""),
                    root.path("urlscheme").asText(""),
                    root.path("img").asText(""));
            if (payUrl.isBlank()) {
                throw gatewayFailure(request.paymentNo(), response.statusCode(), root, "response missing payurl/qrcode", true);
            }
            Map<String, String> meta = new LinkedHashMap<>();
            String tradeNo = root.path("trade_no").isNull() ? "" : root.path("trade_no").asText("");
            if (!tradeNo.isBlank()) {
                meta.put("trade_no", tradeNo);
            }
            String qrcode = root.path("qrcode").isNull() ? "" : root.path("qrcode").asText("");
            if (!qrcode.isBlank()) {
                meta.put("qrcode", qrcode);
            }
            String img = root.path("img").isNull() ? "" : root.path("img").asText("");
            if (!img.isBlank()) {
                meta.put("img", img);
            }
            return new PaymentCreateResult(
                    request.paymentNo(),
                    providerCode(),
                    "MAPI",
                    payUrl,
                    Collections.unmodifiableMap(meta));
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new PaymentGatewayException("ZPay mapi.php request interrupted", ex, "ZPAY",
                    PaymentGatewayException.ErrorCategory.TIMEOUT_OR_NETWORK, "request interrupted");
        } catch (PaymentGatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new PaymentGatewayException("ZPay mapi.php request failed: " + redact(ex.getMessage()), ex, "ZPAY",
                    PaymentGatewayException.ErrorCategory.TIMEOUT_OR_NETWORK, redact(ex.getMessage()));
        }
    }

    private Map<String, String> buildBaseCheckoutParams(PaymentRequest request, boolean mapiMode) {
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
        if (mapiMode) {
            String clientIp = (request.clientIp() == null || request.clientIp().isBlank())
                    ? "127.0.0.1"
                    : request.clientIp().trim();
            params.put("clientip", clientIp);
            params.put("device", "pc");
        }
        if (config.cid() != null && !config.cid().isBlank()) {
            params.put("cid", config.cid().trim());
        }
        if (request.extraParam() != null && !request.extraParam().isBlank()) {
            params.put("param", request.extraParam().trim());
        }
        return params;
    }

    @Override
    public PaymentQuery query(String paymentNo) {
        if (paymentNo == null || !PAYMENT_NO_PATTERN.matcher(paymentNo).matches()) {
            return new PaymentQuery(paymentNo, null, false, false, null, null, "INVALID_PAYMENT_NO", false);
        }
        String url = endpointBaseUrl
                + "/api.php?act=order&pid=" + urlEncode(config.pid())
                + "&key=" + urlEncode(config.key())
                + "&out_trade_no=" + urlEncode(paymentNo);
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(url))
                    .timeout(requestTimeout)
                    .header("Accept", "*/*")
                    .GET()
                    .build();
            HttpResponse<String> response =
                    httpClient.send(request, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new PaymentQuery(
                        paymentNo, null, false, false, null, null, "HTTP_" + response.statusCode(), false);
            }
            return parseQueryResponse(paymentNo, response.body());
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new PaymentQuery(paymentNo, null, false, false, null, null, "INTERRUPTED", false);
        } catch (Exception ex) {
            String safeErr = redact(ex.getMessage());
            if (safeErr.isBlank()) {
                safeErr = ex.getClass().getSimpleName();
            }
            log.warn("ZPay query failed out_trade_no={} error={}", redactPaymentNo(paymentNo), safeErr);
            return new PaymentQuery(paymentNo, null, false, false, null, null, safeErr, false);
        }
    }

    /**
     * 解析 ZPay api.php?act=order 响应（T-27 真单实测校准）：
     * 1. 响应头实测为 text/html; charset=utf-8，统一由 String 响应体经 ObjectMapper.readTree 解析；
     * 2. code 异构兼容：成功为 1/"1"，失败可能为整数 0（如 {"code":0,"msg":"订单编号不存在"}）或字符串 "error"；
     * 3. status 真实三态：0 = 未支付（trade_no 为 null）、1 = 已支付（28 位流水号）、2 = 已退款（REFUNDED，严禁再判为已支付）；
     * 4. endtime 全周期停留在 addtime（Asia/Shanghai），严禁以 endtime 判付，仅当 status=1 时转 UTC Instant 记录。
     */
    public PaymentQuery parseQueryResponse(String expectedPaymentNo, String responseJson) {
        try {
            JsonNode root = parseZPayJsonObject(responseJson);
            String codeText = root.path("code").asText("");
            String msg = redact(root.path("msg").asText(""));
            if (!"1".equals(codeText)) {
                boolean missing = ORDER_NOT_FOUND_PATTERN.matcher(msg).matches();
                if (!missing) {
                    gatewayFailure(expectedPaymentNo, 200, root, msg.isBlank() ? "ZPay query rejected" : msg);
                }
                return new PaymentQuery(expectedPaymentNo, null, false, false, null, null, msg, missing, false);
            }

            String respPid = root.path("pid").asText("");
            if (!config.pid().equals(respPid)) {
                return new PaymentQuery(
                        expectedPaymentNo, null, false, false, null, null, "PID_MISMATCH", false, false);
            }

            String outTradeNo = root.path("out_trade_no").asText("");
            if (!expectedPaymentNo.equals(outTradeNo)) {
                return new PaymentQuery(
                        expectedPaymentNo, null, false, false, null, null, "OUT_TRADE_NO_MISMATCH", false, false);
            }

            JsonNode statusNode = root.path("status");
            String statusText = (statusNode.isMissingNode() || statusNode.isNull())
                    ? ""
                    : statusNode.asText("").trim();
            if (!"0".equals(statusText) && !"1".equals(statusText) && !"2".equals(statusText)) {
                return new PaymentQuery(
                        outTradeNo,
                        null,
                        false,
                        false,
                        null,
                        null,
                        "UNKNOWN_STATUS_" + (statusText.isBlank() ? "EMPTY" : statusText),
                        false,
                        false);
            }
            boolean paid = "1".equals(statusText);
            boolean refunded = "2".equals(statusText);
            JsonNode tradeNoNode = root.path("trade_no");
            String tradeNo = (tradeNoNode.isMissingNode() || tradeNoNode.isNull())
                    ? null
                    : tradeNoNode.asText(null);
            String moneyText = root.path("money").isNull() ? "" : root.path("money").asText("");
            BigDecimal paidAmount = moneyText.isBlank() ? null : new BigDecimal(moneyText);

            // 严禁以 endtime 是否存在判付（实测未支付单 endtime 亦等于 addtime）
            Instant paidAtUtc = null;
            String endTimeText = root.path("endtime").isNull() ? "" : root.path("endtime").asText("");
            if (paid && !endTimeText.isBlank()) {
                LocalDateTime local = LocalDateTime.parse(endTimeText.trim(), ZPAY_ENDTIME_FORMAT);
                paidAtUtc = local.atZone(SHANGHAI_ZONE).toInstant();
            }

            return new PaymentQuery(
                    outTradeNo, tradeNo, true, paid, paidAmount, paidAtUtc, msg, false, refunded);
        } catch (Exception e) {
            throw new PaymentGatewayException(
                    "Failed to parse ZPay query response: " + redact(e.getMessage()), e);
        }
    }

    /**
     * 原路退款护栏（遵循 ZPAY-INTEGRATION-SPEC.md 第 2.6 节）：
     * 1. 强制全额退款校验；
     * 2. originalRefundEnabled 默认 false 时自动降级 OFFLINE_RECORD 人工登记；
     * 3. 开启原路退款时仅单次 POST api.php?act=refund，严禁自动 HTTP 重试；
     *    读超时或网络异常结果未知时严禁标 FAILED/SUCCEEDED，保持 PROCESSING 待人工核销。
     */
    @Override
    public RefundResult refund(String paymentNo, BigDecimal expectedPaidAmount, BigDecimal refundAmount) {
        if (paymentNo == null || !PAYMENT_NO_PATTERN.matcher(paymentNo).matches()) {
            throw new IllegalArgumentException("ZPay refund paymentNo must be 24 numeric digits");
        }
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

        Map<String, String> formParams = new LinkedHashMap<>();
        formParams.put("pid", config.pid());
        formParams.put("key", config.key());
        formParams.put("out_trade_no", paymentNo);
        formParams.put("money", refundAmount.setScale(2, RoundingMode.HALF_UP).toPlainString());

        try {
            HttpRequest httpRequest = HttpRequest.newBuilder(URI.create(endpointBaseUrl + "/api.php?act=refund"))
                    .timeout(requestTimeout)
                    .header("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
                    .header("Accept", "*/*")
                    .POST(HttpRequest.BodyPublishers.ofString(encodeForm(formParams), StandardCharsets.UTF_8))
                    .build();
            HttpResponse<String> response =
                    httpClient.send(httpRequest, HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                return new RefundResult(
                        "GATEWAY_ORIGINAL",
                        "PROCESSING",
                        true,
                        "ZPay refund HTTP " + response.statusCode() + " (result unknown, manual check required)");
            }
            JsonNode root = parseZPayJsonObject(response.body());
            String codeText = root.path("code").asText("");
            String msg = redact(root.path("msg").asText(""));
            if ("1".equals(codeText)) {
                return new RefundResult(
                        "GATEWAY_ORIGINAL",
                        "SUCCEEDED",
                        true,
                        msg.isBlank() ? "ZPay refund succeeded" : msg);
            }
            log.warn("ZPay refund rejected out_trade_no={} httpStatus={} code={} msg={} nodeType={} fields={}",
                    redactPaymentNo(paymentNo), response.statusCode(), codeText, msg,
                    root == null ? "null" : root.getNodeType(), safeFieldNames(root));
            return new RefundResult(
                    "GATEWAY_ORIGINAL",
                    "FAILED",
                    true,
                    msg.isBlank() ? "ZPay refund rejected (code=" + codeText + ")" : msg);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            return new RefundResult(
                    "GATEWAY_ORIGINAL",
                    "PROCESSING",
                    true,
                    "ZPay refund interrupted (result unknown, manual check required)");
        } catch (Exception ex) {
            String safeErr = redact(ex.getMessage());
            return new RefundResult(
                    "GATEWAY_ORIGINAL",
                    "PROCESSING",
                    true,
                    "ZPay refund outcome unknown (" + (safeErr.isBlank() ? ex.getClass().getSimpleName() : safeErr) + ")");
        }
    }

    /** 兼容 ZPay 在部分 Accept 头下返回的二次 JSON 编码字符串。 */
    public static JsonNode parseZPayJsonObject(String body) {
        if (body == null || body.isBlank()) {
            throw new PaymentGatewayException("ZPay response body is empty", null, "ZPAY",
                    PaymentGatewayException.ErrorCategory.INVALID_RESPONSE, "empty response");
        }
        try {
            JsonNode node = OBJECT_MAPPER.readTree(body);
            if (node == null || node.isNull()) {
            throw new PaymentGatewayException("ZPay response body is null", null, "ZPAY",
                    PaymentGatewayException.ErrorCategory.INVALID_RESPONSE, "null response");
            }
            if (node.isTextual() && node.asText().trim().startsWith("{")) {
                node = OBJECT_MAPPER.readTree(node.asText());
            }
            if (node == null || !node.isObject()) {
            throw new PaymentGatewayException("ZPay response is not a JSON object", null, "ZPAY",
                    PaymentGatewayException.ErrorCategory.INVALID_RESPONSE, "non-object response");
            }
            return node;
        } catch (PaymentGatewayException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new PaymentGatewayException("ZPay response JSON parse failed", ex, "ZPAY",
                    PaymentGatewayException.ErrorCategory.INVALID_RESPONSE, "invalid json response");
        }
    }

    private PaymentGatewayException gatewayFailure(String paymentNo, int status, JsonNode node, String fallback) {
        return gatewayFailure(paymentNo, status, node, fallback, false);
    }

    private PaymentGatewayException gatewayFailure(
            String paymentNo, int status, JsonNode node, String fallback, boolean preferFallback) {
        String code = node == null ? "" : node.path("code").asText("");
        String msg = (node == null || preferFallback) ? redact(fallback) : redact(node.path("msg").asText(fallback));
        log.warn("ZPay failure out_trade_no={} httpStatus={} code={} msg={} nodeType={} fields={}",
                redactPaymentNo(paymentNo), status, code, msg,
                node == null ? "null" : node.getNodeType(), safeFieldNames(node));
        String safe = msg.isBlank() ? "unknown error" : msg;
        PaymentGatewayException.ErrorCategory category = classifyFailure(safe, preferFallback);
        return new PaymentGatewayException("ZPay gateway rejected: " + safe, null, "ZPAY", category, safe);
    }

    private static PaymentGatewayException.ErrorCategory classifyFailure(String msg, boolean invalidResponse) {
        if (invalidResponse) return PaymentGatewayException.ErrorCategory.INVALID_RESPONSE;
        String s = msg == null ? "" : msg.toLowerCase(Locale.ROOT);
        if (s.contains("余额不足") || s.contains("手续费") || s.contains("欠费") || s.contains("额度不足")
                || (s.contains("fee") && s.contains("balance")) || s.contains("insufficient balance")
                || s.contains("balance not enough")) return PaymentGatewayException.ErrorCategory.INSUFFICIENT_FEE_BALANCE;
        return PaymentGatewayException.ErrorCategory.CHANNEL_REJECTED;
    }

    private static String safeFieldNames(JsonNode node) {
        if (node == null || !node.isObject()) return "[]";
        java.util.List<String> keys = new java.util.ArrayList<>();
        node.fieldNames().forEachRemaining(k -> { if (!k.equalsIgnoreCase("key") && !k.equalsIgnoreCase("sign")) keys.add(k); });
        return keys.toString();
    }

    private static String redactPaymentNo(String value) {
        if (value == null || value.length() <= 6) return "***";
        return value.substring(0, 3) + "***" + value.substring(value.length() - 3);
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
        return redactSensitiveText(text, "");
    }

    public static String redactSensitiveText(String text, String secretKey) {
        if (text == null) {
            return "";
        }
        String redacted = KEY_QUERY_REDACT.matcher(text).replaceAll("$1***");
        redacted = SIGN_QUERY_REDACT.matcher(redacted).replaceAll("$1***");
        if (secretKey != null && secretKey.length() >= 4) {
            redacted = redacted.replace(secretKey, "***");
            String encoded = urlEncode(secretKey);
            if (!encoded.equals(secretKey)) {
                redacted = redacted.replace(encoded, "***");
            }
        }
        return redacted;
    }

    private String redact(String text) {
        return redactSensitiveText(text, config.key());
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

    private static String encodeForm(Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> entry : params.entrySet()) {
            if (!sb.isEmpty()) {
                sb.append('&');
            }
            sb.append(urlEncode(entry.getKey())).append('=').append(urlEncode(entry.getValue()));
        }
        return sb.toString();
    }

    private static String urlEncode(String value) {
        return URLEncoder.encode(value == null ? "" : value, StandardCharsets.UTF_8);
    }

    private static String firstNonBlank(String... candidates) {
        for (String c : candidates) {
            if (c != null && !c.isBlank()) {
                return c.trim();
            }
        }
        return "";
    }
}

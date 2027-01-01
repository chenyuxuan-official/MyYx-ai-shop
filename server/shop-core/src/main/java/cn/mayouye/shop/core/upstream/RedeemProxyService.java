package cn.mayouye.shop.core.upstream;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Semaphore;
import org.springframework.stereotype.Service;

/**
 * 模式 A 站内直充代理服务（/api/redeem/**）：
 * 1. 统一转发至已启用上游渠道的 POST /api/reseller/open（X-Api-Key + X-Api-Secret 仅服务端附加）；
 * 2. 安全红线：redeem_submit 接收的买家 sessionJson 仅在内存瞬时转发，绝对不落库、绝对不写入任何日志或异常信息；
 * 3. Google One 插件下载代理严格校验已启用白名单上游渠道，杜绝任意 URL SSRF 与敏感响应头透传。
 */
@Service
public class RedeemProxyService {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final int RATE_LIMIT_LOOKUP_PER_MIN = 30;
    private static final int RATE_LIMIT_SUBMIT_PER_MIN = 15;
    private static final int RATE_LIMIT_POLL_PER_MIN = 60;
    private static final int RATE_LIMIT_EXTENSION_PER_MIN = 5;
    private static final int MAX_SESSION_JSON_LENGTH = 65_536;
    private final Semaphore extensionDownloadGate = new Semaphore(3);

    public record ActivationGuideVO(
            String title,
            String brandTag,
            List<String> steps,
            String sessionUrl,
            String sessionButtonText,
            boolean showExtensionDownload,
            String extensionDownloadUrl,
            String notes) {}

    public record RedeemLookupVO(
            boolean valid,
            String code,
            String status,
            String planName,
            String brandName,
            String brandCode,
            String region,
            String message,
            ActivationGuideVO activationGuide) {}

    public record RedeemSubmitVO(
            String orderNo,
            String code,
            String status,
            String message) {}

    public record RedeemCaptchaVO(
            String url,
            String expiresAt) {}

    public record RedeemPollVO(
            String orderNo,
            String code,
            String status,
            String codeStatus,
            int progress,
            String stageText,
            String message,
            String accountMasked,
            String planName,
            boolean autoRenewDisabled,
            boolean codeReturned,
            RedeemCaptchaVO captcha,
            String completedAt) {}

    private final UpstreamChannelMapper channelMapper;
    private final UpstreamFulfillmentRecordMapper fulfillmentRecordMapper;
    private final UpstreamChannelService channelService;
    private final DujiaoNextProtocolClient protocolClient;
    private final HmacBlindIndexService hmacBlindIndexService;
    private final RedisGuardService redisGuardService;

    public RedeemProxyService(
            UpstreamChannelMapper channelMapper,
            UpstreamFulfillmentRecordMapper fulfillmentRecordMapper,
            UpstreamChannelService channelService,
            DujiaoNextProtocolClient protocolClient,
            HmacBlindIndexService hmacBlindIndexService,
            RedisGuardService redisGuardService) {
        this.channelMapper = channelMapper;
        this.fulfillmentRecordMapper = fulfillmentRecordMapper;
        this.channelService = channelService;
        this.protocolClient = protocolClient;
        this.hmacBlindIndexService = hmacBlindIndexService;
        this.redisGuardService = redisGuardService;
    }

    public RedeemLookupVO lookup(String rawCode, String clientIp) {
        String code = requireCode(rawCode);
        enforceRateLimit("redeem:lookup:" + normalizeIpKey(clientIp), RATE_LIMIT_LOOKUP_PER_MIN);
        UpstreamChannelEntity channel = resolveChannelForCode(code);
        UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "redeem_lookup");
        body.put("code", code);
        HttpResponse<String> resp = sendRedeemSafely(channel, creds, serializeOrThrow(body));

        JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
        JsonNode data = UpstreamChannelService.unwrapData(root);
        if (data.path("data").isObject()) data = data.path("data");
        JsonNode codeInfo = data.has("codeInfo") && !data.path("codeInfo").isMissingNode()
                ? data.path("codeInfo")
                : (data.has("code_info") ? data.path("code_info") : data);
        JsonNode guideNode = codeInfo.has("activationGuide") ? codeInfo.path("activationGuide")
                : (codeInfo.has("activation_guide") ? codeInfo.path("activation_guide")
                : (data.has("activationGuide") ? data.path("activationGuide") : data.path("activation_guide")));

        boolean ok = resp.statusCode() >= 200 && resp.statusCode() < 300
                && UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode());
        String status = firstNonBlank(
                UpstreamChannelService.extractText(codeInfo, "status", "code_status"),
                UpstreamChannelService.extractText(data, "status"),
                ok ? "unused" : "invalid").toLowerCase(Locale.ROOT);
        boolean valid = ok && (codeInfo.has("valid")
                ? codeInfo.path("valid").asBoolean(true)
                : (!"invalid".equals(status) && !"expired".equals(status)));

        String planName = firstNonBlank(
                UpstreamChannelService.extractText(codeInfo, "planName", "plan_name", "product_name", "title", "name"),
                UpstreamChannelService.extractText(data, "planName", "plan_name"),
                "站内自动直充套餐");
        String brandName = firstNonBlank(
                UpstreamChannelService.extractText(codeInfo, "brandName", "brand_name", "brand", "label"),
                UpstreamChannelService.extractText(guideNode, "label"),
                inferBrandName(planName));
        String brandCode = firstNonBlank(
                UpstreamChannelService.extractText(codeInfo, "brandCode", "brand_code", "service", "serviceCode", "service_code"),
                inferBrandCode(brandName + " " + planName)).toLowerCase(Locale.ROOT);
        String region = firstNonBlank(
                UpstreamChannelService.extractText(codeInfo, "region", "country", "area", "paymentRegion", "payment_region"),
                "");
        String message = firstNonBlank(
                (resp.statusCode() == 403 || resp.statusCode() == 404 || resp.statusCode() == 409 || resp.statusCode() == 410)
                        ? "卡密无效或已失效，请检查后重试"
                        : UpstreamChannelService.extractText(root, "message", "msg", "error"),
                UpstreamChannelService.extractText(codeInfo, "message"),
                valid ? "" : "卡密无效或已使用");

        ActivationGuideVO guide = buildActivationGuide(guideNode, brandCode, brandName, code);
        return new RedeemLookupVO(valid, code, status, planName, brandName, brandCode, region, message, guide);
    }

    /**
     * 安全红线：sessionJson 仅在内存瞬时序列化并透传上游，绝不写库、绝不记录日志、绝不拼接到异常消息。
     */
    public RedeemSubmitVO submit(String rawCode, String sessionJson, String clientIp) {
        String code = requireCode(rawCode);
        if (sessionJson == null || sessionJson.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "请粘贴完整的一次性 Session 凭证");
        }
        if (sessionJson.length() > MAX_SESSION_JSON_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "凭证内容长度超出限制，请仅粘贴有效的 Session JSON");
        }
        enforceRateLimit("redeem:submit:" + normalizeIpKey(clientIp), RATE_LIMIT_SUBMIT_PER_MIN);
        UpstreamChannelEntity channel = resolveChannelForCode(code);
        UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "redeem_submit");
        body.put("code", code);
        body.put("session_json", sessionJson.trim());
        String serialized = serializeOrThrow(body);
        body.clear(); // 尽早释放引用

        HttpResponse<String> resp = sendRedeemSafely(channel, creds, serialized);
        JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
        JsonNode data = UpstreamChannelService.unwrapData(root);
        if (data.path("order").isObject()) data = data.path("order");

        if (resp.statusCode() < 200 || resp.statusCode() >= 300
                || !UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode())) {
            String msg = sanitizeRedeemMessage(
                    UpstreamChannelService.extractText(root, "message", "msg", "error"),
                    "提交直充失败，请检查凭证是否完整后重试");
            throw new BusinessException(ErrorCode.INVALID_PARAM, msg);
        }

        String orderNo = firstNonBlank(
                UpstreamChannelService.extractText(data, "order_no", "orderNo", "task_id", "id"),
                UpstreamChannelService.extractText(root, "order_no", "orderNo"));
        String status = firstNonBlank(
                UpstreamChannelService.extractText(data, "status"),
                "processing").toLowerCase(Locale.ROOT);
        String message = sanitizeRedeemMessage(
                UpstreamChannelService.extractText(data, "message", "msg"),
                "已接收一次性凭证并开始直充");
        return new RedeemSubmitVO(orderNo, code, status, message);
    }

    public RedeemPollVO poll(String rawCode, String orderNo, String clientIp) {
        String code = requireCode(rawCode);
        enforceRateLimit("redeem:poll:" + normalizeIpKey(clientIp), RATE_LIMIT_POLL_PER_MIN);
        UpstreamChannelEntity channel = resolveChannelForCode(code);
        UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);

        Map<String, Object> body = new LinkedHashMap<>();
        body.put("action", "redeem_poll");
        body.put("code", code);
        if (orderNo != null && !orderNo.isBlank()) {
            body.put("order_no", orderNo.trim());
        }
        HttpResponse<String> resp = sendRedeemSafely(channel, creds, serializeOrThrow(body));
        JsonNode root = UpstreamChannelService.parseJsonOrEmpty(resp.body());
        JsonNode data = UpstreamChannelService.unwrapData(root);
        if (data.path("order").isObject()) data = data.path("order");

        if (resp.statusCode() < 200 || resp.statusCode() >= 300
                || !UpstreamChannelService.isUpstreamSuccess(root, resp.statusCode())) {
            throw new BusinessException(
                    ErrorCode.FULFILLMENT_FAILED,
                    sanitizeRedeemMessage(UpstreamChannelService.extractText(root, "message", "msg", "error"),
                            "获取直充进度失败，请稍后重试"));
        }

        String rawStatus = firstNonBlank(
                UpstreamChannelService.extractText(data, "status", "state"),
                "processing").toLowerCase(Locale.ROOT);
        String codeStatus = firstNonBlank(
                firstNonBlank(UpstreamChannelService.extractText(root, "cardStage", "card_stage"),
                        UpstreamChannelService.extractText(data, "codeStatus", "code_status")),
                "").toLowerCase(Locale.ROOT);

        String normalizedStatus = normalizePollStatus(rawStatus, codeStatus);
        int progress = data.path("progress").isInt()
                ? Math.max(0, Math.min(100, data.path("progress").asInt()))
                : defaultProgressFor(normalizedStatus);

        JsonNode capNode = data.path("captcha");
        RedeemCaptchaVO captcha = null;
        if (capNode != null && capNode.isObject()) {
            String capUrl = UpstreamChannelService.extractText(capNode, "url", "captcha_url");
            String expiresAt = UpstreamChannelService.extractText(capNode, "expiresAt", "expires_at");
            if (!capUrl.isBlank() && (capUrl.startsWith("https://") || capUrl.startsWith("http://"))) {
                captcha = new RedeemCaptchaVO(capUrl, expiresAt.isBlank() ? null : expiresAt);
            }
        }
        if (captcha == null) {
            String fallbackCapUrl = UpstreamChannelService.extractText(data, "captcha_url", "captchaUrl");
            if (!fallbackCapUrl.isBlank() && (fallbackCapUrl.startsWith("https://") || fallbackCapUrl.startsWith("http://"))) {
                String expiresAt = UpstreamChannelService.extractText(data, "captcha_expires_at", "captchaExpiresAt");
                captcha = new RedeemCaptchaVO(fallbackCapUrl, expiresAt.isBlank() ? null : expiresAt);
            }
        }

        boolean codeReturned = data.path("codeReturned").asBoolean(false)
                || data.path("code_returned").asBoolean(false)
                || "unused_returned".equals(codeStatus)
                || "unused".equals(codeStatus);
        boolean autoRenewDisabled = data.path("subscriptionCancelled").asBoolean(false)
                || data.path("subscription_cancelled").asBoolean(false)
                || (!data.has("autoRenewDisabled") && !data.has("auto_renew_disabled")
                ? "succeeded".equals(normalizedStatus)
                : (data.path("autoRenewDisabled").asBoolean(false) || data.path("auto_renew_disabled").asBoolean(false)));

        String resolvedOrderNo = firstNonBlank(
                UpstreamChannelService.extractText(data, "order_no", "orderNo"),
                orderNo == null ? "" : orderNo.trim());
        String stageText = firstNonBlank(
                UpstreamChannelService.extractText(data, "stageText", "stage_text", "stage"),
                defaultStageText(normalizedStatus));
        String message = sanitizeRedeemMessage(
                UpstreamChannelService.extractText(data, "message", "msg", "error", "failure_reason", "failureMessage"),
                "");
        String accountMasked = UpstreamChannelService.extractText(data, "accountMasked", "account_masked", "email_masked", "account", "targetEmail");
        String planName = UpstreamChannelService.extractText(data, "planName", "plan_name", "product_name");
        String completedAt = UpstreamChannelService.extractText(data, "completedAt", "completed_at");
        if (completedAt.isBlank() && "succeeded".equals(normalizedStatus)) {
            completedAt = UpstreamChannelService.extractText(data, "updatedAt", "updated_at");
        }

        return new RedeemPollVO(
                resolvedOrderNo,
                code,
                normalizedStatus,
                codeStatus,
                progress,
                stageText,
                message,
                accountMasked,
                planName,
                autoRenewDisabled,
                codeReturned,
                captcha,
                completedAt.isBlank() ? null : completedAt);
    }

    /**
     * Google One 插件下载代理（仅允许数据库已配置且启用的白名单渠道，防 SSRF，严禁透传上游敏感响应头）。
     */
    public DujiaoNextProtocolClient.BinaryDownloadResult downloadGoogleExtension(String rawCode, Long channelId, String clientIp) {
        enforceRateLimit("redeem:ext:" + normalizeIpKey(clientIp), RATE_LIMIT_EXTENSION_PER_MIN);
        if (!extensionDownloadGate.tryAcquire()) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "当前插件下载人数较多，请几秒后重试");
        }
        try {
            UpstreamChannelEntity channel;
            if (channelId != null) {
                channel = channelMapper.selectById(channelId);
                if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())
                        || !"IN_SITE_PROXY".equals(channel.getRedeemMode())) {
                    throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "指定的直充渠道不可用");
                }
            } else if (rawCode != null && !rawCode.isBlank()) {
                channel = resolveChannelForCode(rawCode.trim());
            } else {
                channel = resolveDefaultInSiteChannel();
            }
            UpstreamChannelService.UpstreamCredentials creds = channelService.decryptCredentials(channel);
            DujiaoNextProtocolClient.BinaryDownloadResult res = protocolClient.downloadGoogleExtension(
                    channel.getBaseUrl(), creds.apiKey(), creds.apiSecret());
            if (res.statusCode() < 200 || res.statusCode() >= 300) {
                throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "插件下载暂不可用，请稍后重试");
            }
            return res;
        } finally {
            extensionDownloadGate.release();
        }
    }

    private UpstreamChannelEntity resolveChannelForCode(String code) {
        String codeHash = hmacBlindIndexService.hashNormalizedCode(code.trim());
        UpstreamFulfillmentRecordEntity rec = fulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getCodeHash, codeHash)
                        .orderByDesc(UpstreamFulfillmentRecordEntity::getId)
                        .last("LIMIT 1"));
        if (rec != null && rec.getChannelId() != null) {
            UpstreamChannelEntity matched = channelMapper.selectById(rec.getChannelId());
            if (matched != null && Integer.valueOf(1).equals(matched.getIsActive())
                    && "IN_SITE_PROXY".equals(matched.getRedeemMode())) {
                return matched;
            }
        }
        return resolveDefaultInSiteChannel();
    }

    private UpstreamChannelEntity resolveDefaultInSiteChannel() {
        UpstreamChannelEntity fallback = channelMapper.selectOne(
                new LambdaQueryWrapper<UpstreamChannelEntity>()
                        .eq(UpstreamChannelEntity::getIsActive, 1)
                        .eq(UpstreamChannelEntity::getRedeemMode, "IN_SITE_PROXY")
                        .orderByAsc(UpstreamChannelEntity::getId)
                        .last("LIMIT 1"));
        if (fallback == null) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "站内直充通道暂未启用，请联系客服");
        }
        return fallback;
    }

    private HttpResponse<String> sendRedeemSafely(
            UpstreamChannelEntity channel, UpstreamChannelService.UpstreamCredentials creds, String serializedBody) {
        try {
            return protocolClient.redeem(channel.getBaseUrl(), creds.apiKey(), creds.apiSecret(), serializedBody);
        } catch (DujiaoNextProtocolClient.UpstreamTimeoutException ex) {
            throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "直充通道响应超时，请稍后重试");
        } catch (IllegalArgumentException ex) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE, "直充通道地址安全校验未通过");
        } catch (RuntimeException ex) {
            throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "直充通道暂不可用，请稍后重试");
        }
    }

    private ActivationGuideVO buildActivationGuide(JsonNode guideNode, String brandCode, String brandName, String code) {
        List<String> steps = new ArrayList<>();
        JsonNode stepsNode = guideNode == null ? null : (guideNode.path("guideSteps").isArray() ? guideNode.path("guideSteps")
                : (guideNode.path("guide_steps").isArray() ? guideNode.path("guide_steps") : guideNode.path("steps")));
        if (stepsNode != null && stepsNode.isArray()) {
            for (JsonNode s : stepsNode) {
                String txt = s.isTextual() ? s.asText("").trim() : UpstreamChannelService.extractText(s, "text", "desc", "title");
                if (!txt.isBlank()) {
                    steps.add(txt);
                }
            }
        }
        boolean showExt = guideNode != null
                && (guideNode.path("showExtensionDownload").asBoolean(false)
                        || guideNode.path("show_extension_download").asBoolean(false));
        if (!showExt && brandCode.contains("google")) {
            showExt = true;
        }
        String sessionUrl = guideNode == null
                ? ""
                : UpstreamChannelService.extractText(guideNode, "sessionUrl", "session_url", "loginUrl", "url", "quickLinkUrl", "quick_link_url");
        if (!sessionUrl.isBlank() && !sessionUrl.startsWith("https://") && !sessionUrl.startsWith("http://")) {
            sessionUrl = "";
        }
        if (sessionUrl.isBlank()) {
            if (brandCode.contains("chatgpt") || brandCode.contains("openai")) {
                sessionUrl = "https://chatgpt.com/api/auth/session";
            } else if (brandCode.contains("grok")) {
                sessionUrl = "https://grok.com";
            }
        }
        if (steps.isEmpty()) {
            if (showExt) {
                steps = List.of(
                        "先下载并安装下方 Google One 辅助提取插件。",
                        "在当前浏览器登录您要充值的 Google 账号，通过插件一键复制一次性凭证。",
                        "回到本页粘贴提交，系统自动完成直充。");
            } else {
                steps = List.of(
                        "在当前浏览器登录您要充值的官网账号（无需退出登录）。",
                        "点击下方「一键跳转获取」，在新标签页全选（Ctrl+A）并复制完整 Session JSON。",
                        "回到本页粘贴提交，系统自动完成直充并关闭次月续费。");
            }
        }
        String title = firstNonBlank(
                guideNode == null ? "" : UpstreamChannelService.extractText(guideNode, "title", "guideTitle", "guide_title"),
                "如何获取一次性凭证");
        String brandTag = firstNonBlank(
                guideNode == null ? "" : UpstreamChannelService.extractText(guideNode, "brandTag", "brand_tag", "label"),
                brandName.isBlank() ? "站内直充指引" : brandName + " 专用");
        String btnText = firstNonBlank(
                guideNode == null ? "" : UpstreamChannelService.extractText(guideNode, "sessionButtonText", "session_button_text", "quickLinkLabel", "quick_link_label"),
                "一键跳转官网获取 Session");
        String notes = guideNode == null ? "" : UpstreamChannelService.extractText(guideNode, "notes", "tips", "notice", "credentialPlaceholder");
        String extUrl = showExt
                ? "/api/redeem/google-extension?code=" + URLEncoder.encode(code, StandardCharsets.UTF_8)
                : "";
        return new ActivationGuideVO(title, brandTag, steps, sessionUrl, btnText, showExt, extUrl, notes);
    }

    private void enforceRateLimit(String bucketKey, int maxPerMinute) {
        if (!redisGuardService.allowRateLimit(bucketKey, maxPerMinute, Duration.ofMinutes(1))) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "操作过于频繁，请稍候片刻再试");
        }
    }

    private static String normalizePollStatus(String rawStatus, String codeStatus) {
        if ("awaiting_captcha".equals(rawStatus) || rawStatus.contains("captcha")) {
            return "awaiting_captcha";
        }
        if ("succeeded".equals(rawStatus) || "success".equals(rawStatus) || "completed".equals(rawStatus)
                || "redeemed_succeeded".equals(codeStatus)) {
            return "succeeded";
        }
        if ("failed".equals(rawStatus) || "error".equals(rawStatus) || "cancelled".equals(rawStatus)
                || "unused_returned".equals(codeStatus)) {
            return "failed";
        }
        return "processing";
    }

    private static int defaultProgressFor(String status) {
        return switch (status) {
            case "succeeded" -> 100;
            case "awaiting_captcha" -> 75;
            case "failed" -> 100;
            default -> 45;
        };
    }

    private static String defaultStageText(String status) {
        return switch (status) {
            case "succeeded" -> "直充已完成，已自动关闭次月续费";
            case "awaiting_captcha" -> "等待您在新窗口完成官网人机验证";
            case "failed" -> "直充未完成";
            default -> "正在对接官网通道完成直充…";
        };
    }

    private static String inferBrandName(String planName) {
        String low = planName == null ? "" : planName.toLowerCase(Locale.ROOT);
        if (low.contains("grok")) return "Grok";
        if (low.contains("google") || low.contains("gemini")) return "Google One";
        if (low.contains("claude")) return "Claude";
        return "OpenAI";
    }

    private static String inferBrandCode(String text) {
        String low = text == null ? "" : text.toLowerCase(Locale.ROOT);
        if (low.contains("grok")) return "grok";
        if (low.contains("google") || low.contains("gemini")) return "google_one";
        if (low.contains("claude")) return "claude";
        if (low.contains("gpt") || low.contains("openai")) return "chatgpt";
        return "generic";
    }

    private static String requireCode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "卡密不能为空");
        }
        String trimmed = raw.trim();
        if (trimmed.length() > 128) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "卡密格式长度超限");
        }
        return trimmed;
    }

    private String normalizeIpKey(String clientIp) {
        String ip = (clientIp == null || clientIp.isBlank()) ? "unknown" : clientIp.trim();
        return hmacBlindIndexService.hashNormalizedCode("ip:" + ip).substring(0, 16);
    }

    private static String serializeOrThrow(Map<String, Object> body) {
        try {
            return JSON.writeValueAsString(body);
        } catch (Exception ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "请求格式异常");
        }
    }

    /** 过滤任何可能误回显 token/cookie/secret 字段的长消息。 */
    private static String sanitizeRedeemMessage(String raw, String fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        String cleaned = raw.trim();
        String lower = cleaned.toLowerCase(Locale.ROOT);
        if (cleaned.length() > 200
                || lower.contains("accesstoken")
                || lower.contains("session_json")
                || lower.contains("bearer ")
                || lower.contains("cookie")
                || lower.contains("eyj")
                || lower.contains("secret")) {
            return fallback;
        }
        return cleaned;
    }

    private static String firstNonBlank(String... values) {
        for (String v : values) {
            if (v != null && !v.isBlank()) {
                return v.trim();
            }
        }
        return "";
    }
}

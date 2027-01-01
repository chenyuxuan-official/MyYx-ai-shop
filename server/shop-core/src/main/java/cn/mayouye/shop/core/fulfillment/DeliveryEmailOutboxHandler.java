package cn.mayouye.shop.core.fulfillment;

import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.upstream.UpstreamChannelService;
import cn.mayouye.shop.infra.mail.MailSender;
import cn.mayouye.shop.infra.outbox.OutboxTaskHandler;
import cn.mayouye.shop.infra.outbox.NonRetryableOutboxException;
import cn.mayouye.shop.infra.persistence.entity.NotificationRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.OutboxTaskEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.mapper.NotificationRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.OutboxTaskMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 订单交付邮件 Outbox 处理器（事务外执行）：
 * 1. 严禁从 payload_json 读取明文卡密，发送时按 orderId 从 voucher_code.code_ciphertext 实时解密；
 * 2. 结合 notification_record 做发信级幂等防重发；
 * 3. 发送成功后回写 shop_order.delivery_email_sent_at。
 */
@Component
public class DeliveryEmailOutboxHandler implements OutboxTaskHandler {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final ShopOrderMapper shopOrderMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;
    private final NotificationRecordMapper notificationRecordMapper;
    private final OutboxTaskMapper outboxTaskMapper;
    private final VoucherInventoryService voucherInventoryService;
    private final UpstreamChannelService upstreamChannelService;
    private final MailSender mailSender;
    private final String callbackBaseUrl;

    public DeliveryEmailOutboxHandler(
            ShopOrderMapper shopOrderMapper,
            VoucherCodeMapper voucherCodeMapper,
            UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper,
            NotificationRecordMapper notificationRecordMapper,
            OutboxTaskMapper outboxTaskMapper,
            VoucherInventoryService voucherInventoryService,
            UpstreamChannelService upstreamChannelService,
            MailSender mailSender,
            @Value("${shop.payment.callback-base-url:https://shop.example.com}") String callbackBaseUrl) {
        this.shopOrderMapper = shopOrderMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.upstreamFulfillmentRecordMapper = upstreamFulfillmentRecordMapper;
        this.notificationRecordMapper = notificationRecordMapper;
        this.outboxTaskMapper = outboxTaskMapper;
        this.voucherInventoryService = voucherInventoryService;
        this.upstreamChannelService = upstreamChannelService;
        this.mailSender = mailSender;
        this.callbackBaseUrl = callbackBaseUrl.endsWith("/")
                ? callbackBaseUrl.substring(0, callbackBaseUrl.length() - 1)
                : callbackBaseUrl;
    }

    @Override
    public boolean supports(String taskType) {
        return "SEND_EMAIL".equals(taskType);
    }

    @Override
    public void handle(OutboxTaskEntity task) {
        try {
            JsonNode payload = OBJECT_MAPPER.readTree(task.getPayloadJson());
            long orderId = payload.path("orderId").asLong();
            String templateCode = payload.path("templateCode").asText("ORDER_DELIVERED");
            boolean forceResend = payload.path("forceResend").asBoolean(false);
            if (orderId <= 0) {
                throw new IllegalArgumentException("Invalid orderId in outbox payload");
            }

            // 发信前核验当前执行者仍持有有效租约，防止租约过期后与新执行者并发重发
            if (task.getId() != null && task.getLockedBy() != null && !task.getLockedBy().isBlank()) {
                int validLease = outboxTaskMapper.countActiveLease(
                        task.getId(), task.getLockedBy(), Instant.now());
                if (validLease <= 0) {
                    return;
                }
            }

            // 发信级幂等校验：自动发信同订单同模板已 SENT 不重复发送；管理员显式重发允许补发
            if (!forceResend) {
                Long alreadySent = notificationRecordMapper.selectCount(new LambdaQueryWrapper<NotificationRecordEntity>()
                        .eq(NotificationRecordEntity::getOrderId, orderId)
                        .eq(NotificationRecordEntity::getChannel, "EMAIL")
                        .eq(NotificationRecordEntity::getTemplateCode, templateCode)
                        .eq(NotificationRecordEntity::getStatus, "SENT"));
                if (alreadySent != null && alreadySent > 0) {
                    return;
                }
            }

            ShopOrderEntity order = shopOrderMapper.selectById(orderId);
            if (order == null) {
                throw new IllegalStateException("Order not found for email task: orderId=" + orderId);
            }
            if (!forceResend && "ORDER_DELIVERED".equals(templateCode) && order.getDeliveryEmailSentAt() != null) {
                return;
            }

            String subject;
            String body;
            if ("ORDER_DELIVERED".equals(templateCode)) {
                String plaintextCode;
                if ("UPSTREAM_API".equals(order.getFulfillmentType())) {
                    UpstreamFulfillmentRecordEntity upRec = upstreamFulfillmentRecordMapper.selectOne(
                            new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                                    .eq(UpstreamFulfillmentRecordEntity::getOrderId, orderId)
                                    .eq(UpstreamFulfillmentRecordEntity::getStatus, "SUCCEEDED")
                                    .last("LIMIT 1"));
                    if (upRec == null || upRec.getCodeCiphertext() == null) {
                        throw new IllegalStateException("Delivered upstream card not found for orderId=" + orderId);
                    }
                    plaintextCode = upstreamChannelService.decryptFulfillmentCode(upRec);
                } else {
                    VoucherCodeEntity voucher = voucherCodeMapper.selectOne(new LambdaQueryWrapper<VoucherCodeEntity>()
                            .eq(VoucherCodeEntity::getOrderId, orderId)
                            .eq(VoucherCodeEntity::getStatus, "DELIVERED")
                            .last("LIMIT 1"));
                    if (voucher == null) {
                        throw new IllegalStateException("Delivered voucher not found for orderId=" + orderId);
                    }
                    plaintextCode = voucherInventoryService.decryptVoucherCode(voucher);
                }
                subject = "【麻油夜宵AI小铺】您的订单 " + order.getOrderNo() + " 卡密已发货";
                body = buildDeliveredBody(order, plaintextCode, callbackBaseUrl);
            } else if ("ORDER_OUT_OF_STOCK".equals(templateCode)) {
                subject = "【麻油夜宵AI小铺】您的订单 " + order.getOrderNo() + " 已支付，正在补货中";
                body = "订单号：" + order.getOrderNo() + "\n当前规格暂时缺货，我们已收到您的付款，补货后将第一时间自动发卡并邮件通知。";
            } else {
                subject = "【麻油夜宵AI小铺】您的订单 " + order.getOrderNo() + " 已受理";
                body = "订单号：" + order.getOrderNo() + "\n我们已收到您的付款，正在为您安排办理。";
            }

            Instant now = Instant.now();
            MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(
                    order.getId(), order.getEmail(), templateCode, subject, body, task.getIdempotencyKey()));

            NotificationRecordEntity record = new NotificationRecordEntity();
            record.setOrderId(order.getId());
            record.setChannel("EMAIL");
            record.setRecipient(order.getEmail());
            record.setTemplateCode(templateCode);
            record.setStatus(result.success() ? "SENT" : "FAILED");
            record.setAttempts(task.getAttempts() == null ? 1 : task.getAttempts());
            record.setProviderMessageId(result.providerMessageId() == null ? "" : result.providerMessageId());
            record.setLastError(result.errorMessage() == null ? "" : result.errorMessage());
            record.setSentAt(result.success() ? now : null);
            record.setCreatedAt(now);
            record.setUpdatedAt(now);
            notificationRecordMapper.insert(record);

            if (!result.success()) {
                if (result.retryable()) {
                    throw new IllegalStateException("Mail send failed: " + result.errorMessage());
                }
                throw new NonRetryableOutboxException("Mail send rejected: " + result.errorMessage());
            }

            if ("ORDER_DELIVERED".equals(templateCode)) {
                shopOrderMapper.markDeliveryEmailSent(order.getId(), now);
            }
        } catch (RuntimeException ex) {
            throw ex;
        } catch (Exception ex) {
            throw new IllegalStateException("Failed to execute email outbox task", ex);
        }
    }

    private static String buildDeliveredBody(ShopOrderEntity order, String plaintextCode, String callbackBaseUrl) {
        StringBuilder sb = new StringBuilder();
        sb.append("订单号：").append(order.getOrderNo()).append('\n');
        sb.append("商品规格：").append(order.getProductNameSnapshot())
                .append(" - ").append(order.getSpecNameSnapshot()).append('\n');
        sb.append("卡密内容：").append(plaintextCode).append('\n');
        String redeemUrl = order.getRedeemUrlSnapshot();
        if (redeemUrl != null && !redeemUrl.isBlank()) {
            String fullUrl = redeemUrl.startsWith("/")
                    ? callbackBaseUrl + redeemUrl + (redeemUrl.contains("?") ? "&code=" : "?code=")
                            + URLEncoder.encode(plaintextCode, StandardCharsets.UTF_8)
                    : redeemUrl;
            sb.append("兑换地址：").append(fullUrl).append('\n');
        }
        if (order.getRedeemGuideSnapshot() != null && !order.getRedeemGuideSnapshot().isBlank()) {
            sb.append("兑换指引：\n").append(order.getRedeemGuideSnapshot()).append('\n');
        }
        return sb.toString();
    }
}

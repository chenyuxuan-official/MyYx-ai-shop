package cn.mayouye.shop.core.upstream;

import cn.mayouye.shop.infra.mail.MailSender;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SiteSettingEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.mapper.SiteSettingMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.conditions.update.LambdaUpdateWrapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import cn.mayouye.shop.paymentgateway.PaymentGatewayException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

/**
 * 店主告警邮件服务（低余额预警、上游拉卡失败、涨价熔断拦截）。
 * 严格复用现有 MailSender Bean（生产走既有 Resend API Key，严禁改动或替换密钥）。
 */
@Service
public class OwnerAlertService {

    private static final Logger log = LoggerFactory.getLogger(OwnerAlertService.class);
    private static final Duration LOW_BALANCE_ALERT_COOLDOWN = Duration.ofMinutes(60);
    private static final ExecutorService PAYMENT_ALERT_EXECUTOR = Executors.newFixedThreadPool(2, r -> {
        Thread t = new Thread(r, "payment-owner-alert");
        t.setDaemon(true);
        return t;
    });

    private final SiteSettingMapper siteSettingMapper;
    private final UpstreamChannelMapper upstreamChannelMapper;
    private final MailSender mailSender;
    private final RedisGuardService redisGuardService;
    private final String fallbackOwnerAlertEmail;

    public OwnerAlertService(
            SiteSettingMapper siteSettingMapper,
            UpstreamChannelMapper upstreamChannelMapper,
            MailSender mailSender,
            RedisGuardService redisGuardService,
            @Value("${shop.alert.owner-email:}") String fallbackOwnerAlertEmail) {
        this.siteSettingMapper = siteSettingMapper;
        this.upstreamChannelMapper = upstreamChannelMapper;
        this.mailSender = mailSender;
        this.redisGuardService = redisGuardService;
        this.fallbackOwnerAlertEmail = fallbackOwnerAlertEmail == null ? "" : fallbackOwnerAlertEmail.trim();
    }

    public String resolveOwnerAlertEmail() {
        SiteSettingEntity setting = siteSettingMapper.selectOne(new LambdaQueryWrapper<SiteSettingEntity>()
                .eq(SiteSettingEntity::getSettingKey, "owner_alert_email")
                .last("LIMIT 1"));
        if (setting != null && setting.getSettingValue() != null && !setting.getSettingValue().isBlank()) {
            return setting.getSettingValue().trim();
        }
        return fallbackOwnerAlertEmail;
    }

    public boolean sendLowBalanceAlertIfDue(UpstreamChannelEntity channel, BigDecimal currentBalance) {
        if (channel == null || currentBalance == null || channel.getLowBalanceThreshold() == null) {
            return false;
        }
        if (currentBalance.compareTo(channel.getLowBalanceThreshold()) > 0) {
            return false;
        }
        Instant now = Instant.now();
        if (channel.getLastLowBalanceAlertAt() != null
                && Duration.between(channel.getLastLowBalanceAlertAt(), now).compareTo(LOW_BALANCE_ALERT_COOLDOWN) < 0) {
            return false;
        }
        // P2-1 并发原子节流 + 局部更新，防止多单同时扣款重复轰炸店主邮箱或覆写渠道配置
        String cooldownKey = "upstream:alert:lowbal:" + channel.getId();
        if (!redisGuardService.setIfAbsent(cooldownKey, "1", LOW_BALANCE_ALERT_COOLDOWN)) {
            return false;
        }
        String recipient = resolveOwnerAlertEmail();
        if (recipient == null || recipient.isBlank()) {
            redisGuardService.deleteKey(cooldownKey);
            log.warn("Owner alert email not configured; skipping low-balance alert for channelId={}", channel.getId());
            return false;
        }
        String subject = "【麻油夜宵AI小铺·告警】上游渠道「" + channel.getName() + "」余额不足";
        String body = "上游渠道：" + channel.getName() + " (ID=" + channel.getId() + ")\n"
                + "当前可用余额：" + fmt(currentBalance) + " " + safeCurrency(channel.getBalanceCurrency()) + "\n"
                + "告警阈值：" + fmt(channel.getLowBalanceThreshold()) + " " + safeCurrency(channel.getBalanceCurrency()) + "\n"
                + "请及时前往上游渠道充值，避免影响自动发卡。";
        try {
            MailSender.MailSendResult res = mailSender.send(new MailSender.MailMessage(
                    null,
                    recipient,
                    "OWNER_UPSTREAM_LOW_BALANCE",
                    subject,
                    body,
                    "ALERT:LOW_BAL:" + channel.getId() + ":" + now.getEpochSecond()));
            if (res != null && res.success()) {
                upstreamChannelMapper.update(
                        null,
                        new LambdaUpdateWrapper<UpstreamChannelEntity>()
                                .eq(UpstreamChannelEntity::getId, channel.getId())
                                .set(UpstreamChannelEntity::getLastLowBalanceAlertAt, now)
                                .set(UpstreamChannelEntity::getUpdatedAt, now));
                return true;
            }
            redisGuardService.deleteKey(cooldownKey);
        } catch (Exception ex) {
            redisGuardService.deleteKey(cooldownKey);
            log.warn("Failed to send low-balance owner alert for channelId={}: {}", channel.getId(), ex.getMessage());
        }
        return false;
    }

    public boolean sendFulfillmentAlert(
            ShopOrderEntity order,
            String channelName,
            String failureCode,
            String failureDetail) {
        String recipient = resolveOwnerAlertEmail();
        if (recipient == null || recipient.isBlank()) {
            log.warn("Owner alert email not configured; skipping fulfillment alert for orderNo={}",
                    order == null ? "unknown" : order.getOrderNo());
            return false;
        }
        String orderNo = order == null ? "" : order.getOrderNo();
        String titleTag = "PRICE_EXCEEDED".equals(failureCode)
                ? "上游涨价熔断拦截"
                : ("INSUFFICIENT_BALANCE".equals(failureCode)
                        ? "上游余额不足"
                        : ("IP_FORBIDDEN".equals(failureCode) ? "上游 IP 受限" : "上游拉卡失败"));
        String subject = "【麻油夜宵AI小铺·告警】订单 " + orderNo + " " + titleTag;
        StringBuilder body = new StringBuilder();
        body.append("告警类型：").append(titleTag).append(" (").append(failureCode == null ? "" : failureCode).append(")\n");
        body.append("订单号：").append(orderNo).append('\n');
        if (order != null) {
            body.append("商品规格：").append(order.getProductNameSnapshot())
                    .append(" - ").append(order.getSpecNameSnapshot()).append('\n');
            body.append("实付金额：¥").append(fmt(order.getTotalAmount())).append('\n');
        }
        if (channelName != null && !channelName.isBlank()) {
            body.append("上游渠道：").append(channelName).append('\n');
        }
        body.append("原因摘要：").append(failureDetail == null ? "请登录管理后台核查" : failureDetail).append('\n');
        body.append("处置指引：该订单已平滑转入管理后台「待处理异常」列表，支持「重新向上游拉卡」或「手动补填卡密救急」。");
        try {
            MailSender.MailSendResult res = mailSender.send(new MailSender.MailMessage(
                    order == null ? null : order.getId(),
                    recipient,
                    "OWNER_UPSTREAM_" + (failureCode == null ? "ALERT" : failureCode),
                    subject,
                    body.toString(),
                    "ALERT:FULFILL:" + orderNo + ":" + UUID.randomUUID()));
            return res != null && res.success();
        } catch (Exception ex) {
            log.warn("Failed to send fulfillment owner alert for orderNo={}: {}", orderNo, ex.getMessage());
            return false;
        }
    }

    public void notifyPaymentGatewayFailureAsync(String providerCode,
            PaymentGatewayException.ErrorCategory category, String sanitizedReason,
            String orderNo, String specName, BigDecimal amount) {
        String provider = providerCode == null || providerCode.isBlank() ? "UNKNOWN" : providerCode.trim();
        PaymentGatewayException.ErrorCategory safeCategory = category == null
                ? PaymentGatewayException.ErrorCategory.UNKNOWN : category;
        String reason = sanitizedReason == null ? "支付渠道异常" : sanitizedReason.replaceAll("(?i)(key|sign)=([^&\\s]+)", "$1=[REDACTED]");
        CompletableFuture.runAsync(() -> {
            String[] cooldownKey = {"pay:alert:outage:" + provider};
            try {
                String recipient = resolveOwnerAlertEmail();
                if (recipient.isBlank()) return;
                boolean urgent = safeCategory == PaymentGatewayException.ErrorCategory.INSUFFICIENT_FEE_BALANCE;
                cooldownKey[0] = urgent ? "pay:alert:lowbal:" + provider : cooldownKey[0];
                if (urgent) {
                    if (!redisGuardService.setIfAbsent(cooldownKey[0], "1", Duration.ofMinutes(30))) return;
                } else {
                    long count = redisGuardService.incrementWithTtl("pay:alert:failcnt:" + provider, Duration.ofMinutes(5));
                    if (count < 3 || !redisGuardService.setIfAbsent(cooldownKey[0], "1", Duration.ofMinutes(30))) return;
                }
                String subject = urgent ? "【麻油夜宵AI小铺·紧急告警】ZPay 手续费余额不足，顾客已无法下单"
                        : "【麻油夜宵AI小铺·告警】ZPay 支付通道连续异常";
                String body = "渠道：" + provider + "\n订单号：" + (orderNo == null ? "" : orderNo)
                        + "\n商品规格：" + (specName == null ? "" : specName) + "\n金额：" + fmt(amount)
                        + "\n原因：" + reason + "\n请登录管理后台核查支付渠道状态。";
                MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(null, recipient,
                        "OWNER_PAYMENT_GATEWAY_ALERT", subject, body,
                        "ALERT:PAYMENT:" + provider + ":" + UUID.randomUUID()));
                if (result == null || !result.success()) redisGuardService.deleteKey(cooldownKey[0]);
            } catch (Exception ex) {
                redisGuardService.deleteKey(cooldownKey[0]);
                log.warn("Payment gateway owner alert failed: {}", ex.getMessage());
            }
        }, PAYMENT_ALERT_EXECUTOR);
    }

    private static String fmt(BigDecimal v) {
        return (v == null ? BigDecimal.ZERO : v).setScale(2, RoundingMode.HALF_UP).toPlainString();
    }

    private static String safeCurrency(String c) {
        return (c == null || c.isBlank()) ? "CNY" : c;
    }
}

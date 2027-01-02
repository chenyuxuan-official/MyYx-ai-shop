package cn.mayouye.shop.core.order;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.core.payment.PaymentConfirmService;
import cn.mayouye.shop.core.payment.PaymentGatewayRegistry;
import cn.mayouye.shop.core.upstream.UpstreamChannelService;
import cn.mayouye.shop.core.upstream.OwnerAlertService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.mail.LogMockMailSender;
import cn.mayouye.shop.infra.mail.MailSender;
import cn.mayouye.shop.infra.persistence.entity.CategoryEntity;
import cn.mayouye.shop.infra.persistence.entity.FulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.ManualWorkOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.OrderStatusLogEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentProofEntity;
import cn.mayouye.shop.infra.persistence.entity.PaymentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductBrandEntity;
import cn.mayouye.shop.infra.persistence.entity.ProductSpecEntity;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecFulfillmentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.SpecPaymentMethodEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamSkuCacheEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.CategoryMapper;
import cn.mayouye.shop.infra.persistence.mapper.FulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.ManualWorkOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.OrderStatusLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentProofMapper;
import cn.mayouye.shop.infra.persistence.mapper.PaymentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductBrandMapper;
import cn.mayouye.shop.infra.persistence.mapper.ProductSpecMapper;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecFulfillmentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.SpecPaymentMethodMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamSkuCacheMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.redis.RedisGuardService;
import cn.mayouye.shop.infra.web.TraceIdFilter;
import cn.mayouye.shop.paymentgateway.PaymentCreateResult;
import cn.mayouye.shop.paymentgateway.PaymentGatewayAdapter;
import cn.mayouye.shop.paymentgateway.PaymentGatewayException;
import cn.mayouye.shop.paymentgateway.PaymentQuery;
import cn.mayouye.shop.paymentgateway.PaymentRequest;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * M1-A 核心交易订单服务（真实 MyBatis-Plus + MySQL 8 事务 + Redis 限流/冷却/验证码 + AES-GCM 卡密）。
 */
@Service
public class OrderService {

    private static final Logger log = LoggerFactory.getLogger(OrderService.class);

    private static final DateTimeFormatter ORDER_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC);
    private static final String ORDER_NO_ALPHABET = "23456789ABCDEFGHJKLMNPQRSTUVWXYZ";
    private static final Duration PAY_SYNC_COOLDOWN = Duration.ofSeconds(5);
    private static final Duration RECOVERY_SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final Duration CHECKOUT_SEND_COOLDOWN = Duration.ofSeconds(60);
    private static final Duration CHECKOUT_CODE_TTL = Duration.ofMinutes(10);
    private static final Duration CHECKOUT_LOCK_DURATION = Duration.ofMinutes(15);
    private static final int CHECKOUT_MAX_FAILURES = 5;
    private static final int CHECKOUT_EMAIL_HOURLY_LIMIT = 5;
    private static final int CHECKOUT_IP_HOURLY_LIMIT = 20;
    private static final Duration RECOVERY_CODE_TTL = Duration.ofMinutes(10);
    private static final Duration RECOVERY_LOCK_DURATION = Duration.ofMinutes(15);
    private static final int RECOVERY_MAX_FAILURES = 5;
    private static final int RECOVERY_EMAIL_HOURLY_LIMIT = 5;
    private static final int RECOVERY_IP_HOURLY_LIMIT = 20;
    private static final int MAX_OPEN_ORDERS = 10;
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final SecureRandom secureRandom = new SecureRandom();

    private final CategoryMapper categoryMapper;
    private final ProductBrandMapper productBrandMapper;
    private final ProductSpecMapper productSpecMapper;
    private final FulfillmentMethodMapper fulfillmentMethodMapper;
    private final SpecFulfillmentMethodMapper specFulfillmentMethodMapper;
    private final PaymentMethodMapper paymentMethodMapper;
    private final SpecPaymentMethodMapper specPaymentMethodMapper;
    private final VoucherPoolMapper voucherPoolMapper;
    private final VoucherCodeMapper voucherCodeMapper;
    private final ShopOrderMapper shopOrderMapper;
    private final PaymentRecordMapper paymentRecordMapper;
    private final PaymentProofMapper paymentProofMapper;
    private final OrderStatusLogMapper orderStatusLogMapper;
    private final ManualWorkOrderMapper manualWorkOrderMapper;
    private final UpstreamChannelMapper upstreamChannelMapper;
    private final UpstreamSkuCacheMapper upstreamSkuCacheMapper;
    private final UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper;
    private final VoucherInventoryService voucherInventoryService;
    private final UpstreamChannelService upstreamChannelService;
    private final OrderTokenService orderTokenService;
    private final RedisGuardService redisGuardService;
    private final PaymentGatewayRegistry paymentGatewayRegistry;
    private final PaymentConfirmService paymentConfirmService;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final HmacBlindIndexService hmacBlindIndexService;
    private final MailSender mailSender;
    private final OwnerAlertService ownerAlertService;
    private final TransactionTemplate requiresNewTx;
    private final String callbackBaseUrl;

    public OrderService(
            CategoryMapper categoryMapper,
            ProductBrandMapper productBrandMapper,
            ProductSpecMapper productSpecMapper,
            FulfillmentMethodMapper fulfillmentMethodMapper,
            SpecFulfillmentMethodMapper specFulfillmentMethodMapper,
            PaymentMethodMapper paymentMethodMapper,
            SpecPaymentMethodMapper specPaymentMethodMapper,
            VoucherPoolMapper voucherPoolMapper,
            VoucherCodeMapper voucherCodeMapper,
            ShopOrderMapper shopOrderMapper,
            PaymentRecordMapper paymentRecordMapper,
            PaymentProofMapper paymentProofMapper,
            OrderStatusLogMapper orderStatusLogMapper,
            ManualWorkOrderMapper manualWorkOrderMapper,
            UpstreamChannelMapper upstreamChannelMapper,
            UpstreamSkuCacheMapper upstreamSkuCacheMapper,
            UpstreamFulfillmentRecordMapper upstreamFulfillmentRecordMapper,
            VoucherInventoryService voucherInventoryService,
            UpstreamChannelService upstreamChannelService,
            OrderTokenService orderTokenService,
            RedisGuardService redisGuardService,
            PaymentGatewayRegistry paymentGatewayRegistry,
            PaymentConfirmService paymentConfirmService,
            AesGcmCryptoService aesGcmCryptoService,
            HmacBlindIndexService hmacBlindIndexService,
            MailSender mailSender,
            OwnerAlertService ownerAlertService,
            PlatformTransactionManager transactionManager,
            @Value("${shop.payment.callback-base-url:https://shop.example.com}") String callbackBaseUrl) {
        this.categoryMapper = categoryMapper;
        this.productBrandMapper = productBrandMapper;
        this.productSpecMapper = productSpecMapper;
        this.fulfillmentMethodMapper = fulfillmentMethodMapper;
        this.specFulfillmentMethodMapper = specFulfillmentMethodMapper;
        this.paymentMethodMapper = paymentMethodMapper;
        this.specPaymentMethodMapper = specPaymentMethodMapper;
        this.voucherPoolMapper = voucherPoolMapper;
        this.voucherCodeMapper = voucherCodeMapper;
        this.shopOrderMapper = shopOrderMapper;
        this.paymentRecordMapper = paymentRecordMapper;
        this.paymentProofMapper = paymentProofMapper;
        this.orderStatusLogMapper = orderStatusLogMapper;
        this.manualWorkOrderMapper = manualWorkOrderMapper;
        this.upstreamChannelMapper = upstreamChannelMapper;
        this.upstreamSkuCacheMapper = upstreamSkuCacheMapper;
        this.upstreamFulfillmentRecordMapper = upstreamFulfillmentRecordMapper;
        this.voucherInventoryService = voucherInventoryService;
        this.upstreamChannelService = upstreamChannelService;
        this.orderTokenService = orderTokenService;
        this.redisGuardService = redisGuardService;
        this.paymentGatewayRegistry = paymentGatewayRegistry;
        this.paymentConfirmService = paymentConfirmService;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.hmacBlindIndexService = hmacBlindIndexService;
        this.mailSender = mailSender;
        this.ownerAlertService = ownerAlertService;
        this.callbackBaseUrl = callbackBaseUrl.endsWith("/")
                ? callbackBaseUrl.substring(0, callbackBaseUrl.length() - 1)
                : callbackBaseUrl;
        this.requiresNewTx = new TransactionTemplate(transactionManager);
        this.requiresNewTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    public record CreateRequest(
            String specId,
            String fulfillmentMethodId,
            String paymentMethodId,
            int quantity,
            String email,
            boolean mustReadAck,
            Map<String, String> customerFields,
            String emailVerifyCode) {

        public CreateRequest(
                String specId,
                String fulfillmentMethodId,
                String paymentMethodId,
                int quantity,
                String email,
                boolean mustReadAck) {
            this(specId, fulfillmentMethodId, paymentMethodId, quantity, email, mustReadAck, Map.of(), null);
        }

        public CreateRequest(
                String specId,
                String fulfillmentMethodId,
                String paymentMethodId,
                int quantity,
                String email,
                boolean mustReadAck,
                Map<String, String> customerFields) {
            this(specId, fulfillmentMethodId, paymentMethodId, quantity, email, mustReadAck, customerFields, null);
        }
    }

    public record Payment(
            String paymentNo,
            String channelType,
            String subChannel,
            String payUrl,
            String qrCodePublicUrl) {}

    public record LatestProofVO(
            String reviewStatus,
            String rejectReason,
            Instant submittedAt,
            String proofFileKey) {}

    public record OrderPaymentDetailVO(
            String paymentNo,
            String channelType,
            String subChannel,
            String payUrl,
            String qrCodePublicUrl,
            String paymentDescription,
            LatestProofVO latestProof) {}

    public record DeliveryGuideVO(
            String redeemUrl,
            String redeemBtnText,
            String redeemGuide,
            String demoVideoUrl) {}

    public record CreateResponse(
            String orderNo,
            String orderAccessToken,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            String totalAmount,
            String currency,
            Payment payment,
            Instant expiredAt) {}

    public record Status(
            String orderNo,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            Instant proofSubmittedAt,
            Instant voucherViewedAt,
            Instant deliveryEmailSentAt,
            Instant expiredAt,
            boolean canRevealDelivery,
            int syncCooldownRemainingSec) {}

    public record Detail(
            String orderNo,
            String emailMasked,
            String productNameSnapshot,
            String specNameSnapshot,
            String fulfillmentNameSnapshot,
            String fulfillmentType,
            String totalAmount,
            String currency,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            OrderPaymentDetailVO payment,
            DeliveryGuideVO deliveryGuide,
            Instant proofSubmittedAt,
            Instant voucherViewedAt,
            Instant deliveryEmailSentAt,
            boolean canRevealDelivery,
            Instant expiredAt,
            Instant createdAt,
            String redeemMode,
            Instant paidAt) {}

    public record Reveal(
            String orderNo,
            String voucherCode,
            DeliveryGuideVO deliveryGuide,
            String redeemMode) {

        public String redeemUrl() {
            return deliveryGuide == null ? "" : deliveryGuide.redeemUrl();
        }
    }

    public record Summary(
            String orderNo,
            String orderAccessToken,
            String productNameSnapshot,
            String specNameSnapshot,
            String fulfillmentNameSnapshot,
            String fulfillmentType,
            String totalAmount,
            String currency,
            String orderStatus,
            String paymentStatus,
            String fulfillmentStatus,
            Instant createdAt,
            Instant expiredAt,
            Instant proofSubmittedAt,
            Instant voucherViewedAt,
            Instant deliveryEmailSentAt,
            boolean canRevealDelivery) {}

    public CreateResponse create(CreateRequest request, String idempotencyKey) {
        return create(request, idempotencyKey, "");
    }

    public CreateResponse create(CreateRequest request, String idempotencyKey, String clientIp) {
        if (request == null || request.quantity() != 1) {
            throw new BusinessException(ErrorCode.QUANTITY_LIMITED_TO_ONE);
        }
        String email = normalizeEmail(request.email());
        if (!email.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "邮箱格式不正确");
        }
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "Idempotency-Key 必填");
        }
        String normalizedIdemKey = idempotencyKey.trim();
        if (normalizedIdemKey.length() > 128) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "Idempotency-Key 长度超限");
        }

        // 1. 解析并核验参数后再查幂等键，严禁仅凭 Idempotency-Key 异参重放或对已支付订单重签凭证（P0）
        Long specId = parsePositiveId(request.specId(), "specId");
        Long fulfillmentMethodId = parsePositiveId(request.fulfillmentMethodId(), "fulfillmentMethodId");
        Long paymentMethodId = parsePositiveId(request.paymentMethodId(), "paymentMethodId");

        Optional<CreateResponse> existing = findMatchingExistingByIdempotencyKey(
                normalizedIdemKey, email, specId, fulfillmentMethodId, paymentMethodId, request.quantity());
        if (existing.isPresent()) {
            return existing.get();
        }
        String emailVerifyCode = request.emailVerifyCode() == null ? "" : request.emailVerifyCode().trim();
        if (!emailVerifyCode.matches("\\d{6}")) {
            throw new BusinessException(ErrorCode.INVALID_VERIFY_CODE);
        }

        // 2. 级联校验商品目录、规格、发货方式与支付方式全部上架/启用

        ProductSpecEntity spec = productSpecMapper.selectById(specId);
        if (spec == null || !"ON_SALE".equals(spec.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        ProductBrandEntity brand = productBrandMapper.selectById(spec.getBrandId());
        if (brand == null || !"ON_SALE".equals(brand.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }
        CategoryEntity category = categoryMapper.selectById(brand.getCategoryId());
        if (category == null || !"ACTIVE".equals(category.getStatus())) {
            throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
        }

        if (Integer.valueOf(1).equals(spec.getMustReadAck()) && !request.mustReadAck()) {
            throw new BusinessException(ErrorCode.MUST_READ_REQUIRED);
        }

        FulfillmentMethodEntity fm = fulfillmentMethodMapper.selectById(fulfillmentMethodId);
        SpecFulfillmentMethodEntity sfm = specFulfillmentMethodMapper.selectOne(
                new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                        .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                        .eq(SpecFulfillmentMethodEntity::getMethodId, fulfillmentMethodId)
                        .last("LIMIT 1"));
        if (fm == null || !Integer.valueOf(1).equals(fm.getIsActive())
                || sfm == null || !Integer.valueOf(1).equals(sfm.getIsActive())) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE);
        }

        PaymentMethodEntity pm = paymentMethodMapper.selectById(paymentMethodId);
        SpecPaymentMethodEntity spm = specPaymentMethodMapper.selectOne(
                new LambdaQueryWrapper<SpecPaymentMethodEntity>()
                        .eq(SpecPaymentMethodEntity::getSpecId, specId)
                        .eq(SpecPaymentMethodEntity::getPaymentMethodId, paymentMethodId)
                        .last("LIMIT 1"));
        if (pm == null || !Integer.valueOf(1).equals(pm.getIsActive())
                || spm == null || !Integer.valueOf(1).equals(spm.getIsActive())) {
            throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE);
        }

        // 3. 防刷单限额：同邮箱/同 IP 未完成订单数 < 10
        String normalizedIp = clientIp == null ? "" : clientIp.trim();
        Long openByEmail = shopOrderMapper.selectCount(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getEmail, email)
                .eq(ShopOrderEntity::getOrderStatus, "PENDING_PAYMENT"));
        if (openByEmail != null && openByEmail >= MAX_OPEN_ORDERS) {
            throw new BusinessException(ErrorCode.TOO_MANY_OPEN_ORDERS);
        }
        if (!normalizedIp.isBlank()) {
            Long openByIp = shopOrderMapper.selectCount(new LambdaQueryWrapper<ShopOrderEntity>()
                    .eq(ShopOrderEntity::getClientIp, normalizedIp)
                    .eq(ShopOrderEntity::getOrderStatus, "PENDING_PAYMENT"));
            if (openByIp != null && openByIp >= MAX_OPEN_ORDERS) {
                throw new BusinessException(ErrorCode.TOO_MANY_OPEN_ORDERS);
            }
        }

        // 4. 下单检库存但不预占（按发货方式分流）
        if ("VOUCHER".equals(fm.getType())) {
            VoucherPoolEntity pool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                    .eq(VoucherPoolEntity::getSpecId, specId)
                    .eq(VoucherPoolEntity::getStatus, "ACTIVE")
                    .last("LIMIT 1"));
            boolean hybrid = sfm.getUpstreamChannelId() != null && sfm.getUpstreamSkuId() != null
                    && !sfm.getUpstreamSkuId().isBlank();
            if (pool == null || (!hybrid && !Integer.valueOf(1).equals(sfm.getAllowBackorder())
                    && voucherCodeMapper.countAvailableByPoolId(pool.getId()) <= 0)
                    || (hybrid && voucherCodeMapper.countAvailableByPoolId(pool.getId()) <= 0
                        && !isUpstreamAvailable(sfm))) {
                throw new BusinessException(ErrorCode.OUT_OF_STOCK);
            }
        } else if ("UPSTREAM_API".equals(fm.getType())) {
            requireUpstreamSkuAvailable(sfm);
        } else if ("MANUAL".equals(fm.getType())) {
            Integer remaining = specFulfillmentMethodMapper.remaining(sfm);
            if (remaining != null && remaining <= 0) {
                throw new BusinessException(ErrorCode.OUT_OF_STOCK);
            }
        }

        // 4.5 人工代充动态表单字段校验与分级拆分（publicFields vs AES-GCM secretFields）
        ManualFieldsPrepared preparedManualFields = "MANUAL".equals(fm.getType())
                ? prepareManualFields(sfm.fieldsFor(fm), request.customerFields())
                : null;

        // 5. 服务端重算单价快照：product_spec.price + COALESCE(price_delta_override, price_delta)
        BigDecimal delta = sfm.getPriceDeltaOverride() != null
                ? sfm.getPriceDeltaOverride()
                : (fm.getPriceDelta() == null ? BigDecimal.ZERO : fm.getPriceDelta());
        BigDecimal unitPrice = spec.getPrice().add(delta).setScale(2, RoundingMode.HALF_UP);
        if (unitPrice.compareTo(BigDecimal.ZERO) <= 0) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "商品价格配置异常");
        }

        String checkoutEmailHash = checkoutEmailHash(email);
        if (redisGuardService.isCheckoutLocked(checkoutEmailHash)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证码失败次数过多，已临时锁定");
        }
        RedisGuardService.CheckoutCodeConsumeResult consumeResult = redisGuardService.consumeCheckoutCode(
                checkoutEmailHash, emailVerifyCode, normalizedIdemKey);
        if (consumeResult.failed()) {
            long failures = redisGuardService.recordCheckoutFailure(
                    checkoutEmailHash, CHECKOUT_MAX_FAILURES, CHECKOUT_LOCK_DURATION);
            if (failures >= CHECKOUT_MAX_FAILURES) {
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "连续验证失败 5 次，已临时锁定");
            }
            throw new BusinessException(ErrorCode.INVALID_VERIFY_CODE);
        }
        redisGuardService.clearCheckoutFailureState(checkoutEmailHash);

        String orderNo = generateOrderNo();
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        String payUrl;
        try {
            payUrl = resolvePayUrl(pm, paymentNo, unitPrice, spec.getName(), normalizedIp, orderNo);
        } catch (PaymentGatewayException ex) {
            restoreCheckoutAfterFailure(checkoutEmailHash, emailVerifyCode, normalizedIdemKey, consumeResult);
            ownerAlertService.notifyPaymentGatewayFailureAsync(ex.getProviderCode(), ex.getCategory(),
                    ex.getSanitizedReason(), orderNo, spec.getName(), unitPrice);
            log.warn("Payment gateway unavailable while creating order, traceId={} orderNo={} paymentNo={}",
                    TraceIdFilter.currentTraceId(), redactOrderNo(orderNo), redactPaymentNo(paymentNo));
            throw new BusinessException(ErrorCode.PAYMENT_CHANNEL_UNAVAILABLE, "支付渠道暂不可用，请稍后重试");
        } catch (RuntimeException ex) {
            restoreCheckoutAfterFailure(checkoutEmailHash, emailVerifyCode, normalizedIdemKey, consumeResult);
            throw ex;
        }
        Instant now = Instant.now();
        Instant expiredAt = "MANUAL_QR".equals(pm.getChannelType())
                ? now.plus(Duration.ofHours(24))
                : now.plus(Duration.ofMinutes(30));

        // 6. 原子事务写 shop_order + payment_record + order_status_log；并发同幂等键冲突自动回查胜出单
        try {
            return requiresNewTx.execute(status -> {
                // Share-lock product_spec first (same global lock order as deleteSpec) to prevent ordering archived/deleted specs.
                ProductSpecEntity lockedSpec = productSpecMapper.selectOne(new LambdaQueryWrapper<ProductSpecEntity>()
                        .eq(ProductSpecEntity::getId, specId)
                        .last("FOR SHARE"));
                if (lockedSpec == null || !"ON_SALE".equals(lockedSpec.getStatus())) {
                    throw new BusinessException(ErrorCode.PRODUCT_OFF_SALE);
                }
                // Serialize manual admissions before the first snapshot read in this new transaction.
                if ("MANUAL".equals(fm.getType())) {
                    var locked = specFulfillmentMethodMapper.selectOne(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                            .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                            .eq(SpecFulfillmentMethodEntity::getMethodId, fulfillmentMethodId).last("FOR UPDATE"));
                    if (locked == null || !Integer.valueOf(1).equals(locked.getIsActive())
                            || !java.util.Objects.equals(locked.fieldsFor(fm), sfm.fieldsFor(fm))
                            || !java.util.Objects.equals(locked.getPriceDeltaOverride(), sfm.getPriceDeltaOverride())) {
                        throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE);
                    }
                    Integer remaining = specFulfillmentMethodMapper.remaining(locked);
                    if (remaining != null && remaining <= 0) throw new BusinessException(ErrorCode.OUT_OF_STOCK);
                } else if ("VOUCHER".equals(fm.getType())) {
                    var locked = specFulfillmentMethodMapper.selectOne(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                            .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                            .eq(SpecFulfillmentMethodEntity::getMethodId, fulfillmentMethodId).last("FOR UPDATE"));
                    if (locked == null || !Integer.valueOf(1).equals(locked.getIsActive())
                            || !java.util.Objects.equals(locked.fieldsFor(fm), sfm.fieldsFor(fm))
                            || !java.util.Objects.equals(locked.getPriceDeltaOverride(), sfm.getPriceDeltaOverride())) {
                        throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE);
                    }
                    VoucherPoolEntity lockedPool = voucherPoolMapper.selectOne(new LambdaQueryWrapper<VoucherPoolEntity>()
                            .eq(VoucherPoolEntity::getSpecId, specId).eq(VoucherPoolEntity::getStatus, "ACTIVE").last("LIMIT 1"));
                    boolean hybrid = locked.getUpstreamChannelId() != null && locked.getUpstreamSkuId() != null
                            && !locked.getUpstreamSkuId().isBlank();
                    if (lockedPool == null || (!hybrid && !Integer.valueOf(1).equals(locked.getAllowBackorder())
                            && voucherCodeMapper.countAvailableByPoolId(lockedPool.getId()) <= 0)
                            || (hybrid && voucherCodeMapper.countAvailableByPoolId(lockedPool.getId()) <= 0
                                && !isUpstreamAvailable(locked))) {
                        throw new BusinessException(ErrorCode.OUT_OF_STOCK);
                    }
                } else if ("UPSTREAM_API".equals(fm.getType())) {
                    var locked = specFulfillmentMethodMapper.selectOne(new LambdaQueryWrapper<SpecFulfillmentMethodEntity>()
                            .eq(SpecFulfillmentMethodEntity::getSpecId, specId)
                            .eq(SpecFulfillmentMethodEntity::getMethodId, fulfillmentMethodId).last("FOR UPDATE"));
                    if (locked == null || !Integer.valueOf(1).equals(locked.getIsActive())
                            || !java.util.Objects.equals(locked.getPriceDeltaOverride(), sfm.getPriceDeltaOverride())) {
                        throw new BusinessException(ErrorCode.METHOD_UNAVAILABLE);
                    }
                    requireUpstreamSkuAvailable(locked);
                }
                String effectiveRedeemUrl = resolveOrderRedeemUrlSnapshot(spec, fm, sfm);
                ShopOrderEntity order = new ShopOrderEntity();
                order.setOrderNo(orderNo);
                order.setIdempotencyKey(normalizedIdemKey);
                order.setUserId(null);
                order.setEmail(email);
                order.setClientIp(normalizedIp);
                order.setSpecId(spec.getId());
                order.setFulfillmentMethodId(fm.getId());
                order.setFulfillmentType(fm.getType());
                order.setPaymentMethodId(pm.getId());
                order.setProductNameSnapshot(brand.getName());
                order.setSpecNameSnapshot(spec.getName());
                order.setFulfillmentNameSnapshot(fm.getName());
                order.setRedeemUrlSnapshot(effectiveRedeemUrl);
                order.setRedeemBtnTextSnapshot(spec.getRedeemBtnText() == null ? "" : spec.getRedeemBtnText());
                order.setRedeemGuideSnapshot(spec.getRedeemGuide() == null ? "" : spec.getRedeemGuide());
                order.setDemoVideoUrlSnapshot(spec.getDemoVideoUrl() == null ? "" : spec.getDemoVideoUrl());
                order.setUnitPrice(unitPrice);
                order.setQuantity(1);
                order.setTotalAmount(unitPrice);
                order.setCurrency("CNY");
                order.setOrderStatus("PENDING_PAYMENT");
                order.setPaymentStatus("UNPAID");
                order.setFulfillmentStatus("NOT_STARTED");
                order.setNeedsAttention(0);
                order.setExpiredAt(expiredAt);
                order.setCreatedAt(now);
                order.setUpdatedAt(now);
                shopOrderMapper.insert(order);

                if (preparedManualFields != null) {
                    ManualWorkOrderEntity workOrder = new ManualWorkOrderEntity();
                    workOrder.setOrderId(order.getId());
                    workOrder.setPublicFieldsJson(preparedManualFields.publicFieldsJson());
                    workOrder.setSecretFieldsCiphertext(preparedManualFields.secretFieldsCiphertext());
                    workOrder.setSecretKeyVersion(preparedManualFields.secretKeyVersion());
                    workOrder.setStatus("AWAITING_PAYMENT");
                    workOrder.setResultMessage("");
                    workOrder.setFailureReason("");
                    workOrder.setInternalNote("");
                    workOrder.setCreatedAt(now);
                    workOrder.setUpdatedAt(now);
                    manualWorkOrderMapper.insert(workOrder);
                }

                PaymentRecordEntity paymentRecord = new PaymentRecordEntity();
                paymentRecord.setOrderId(order.getId());
                paymentRecord.setPaymentNo(paymentNo);
                paymentRecord.setPaymentMethodId(pm.getId());
                paymentRecord.setChannelType(pm.getChannelType());
                paymentRecord.setProviderCode(providerFor(pm));
                paymentRecord.setChannelTradeNo(null);
                paymentRecord.setAmount(unitPrice);
                paymentRecord.setCurrency("CNY");
                paymentRecord.setStatus("PENDING");
                paymentRecord.setPayUrl(payUrl);
                paymentRecord.setExpiredAt(expiredAt);
                paymentRecord.setCreatedAt(now);
                paymentRecord.setUpdatedAt(now);
                paymentRecordMapper.insert(paymentRecord);

                OrderStatusLogEntity statusLog = new OrderStatusLogEntity();
                statusLog.setOrderId(order.getId());
                statusLog.setToOrderStatus("PENDING_PAYMENT");
                statusLog.setToPaymentStatus("UNPAID");
                statusLog.setToFulfillmentStatus("NOT_STARTED");
                statusLog.setSource("CUSTOMER");
                statusLog.setReason("Order created");
                statusLog.setTraceId(TraceIdFilter.currentTraceId());
                statusLog.setCreatedAt(now);
                orderStatusLogMapper.insert(statusLog);

                return toCreateResponse(order, paymentRecord, pm.getSubChannel());
            });
        } catch (DuplicateKeyException dup) {
            Optional<CreateResponse> matched = findMatchingExistingByIdempotencyKey(
                            normalizedIdemKey, email, specId, fulfillmentMethodId, paymentMethodId, request.quantity())
                    ;
            if (matched.isPresent()) return matched.get();
            restoreCheckoutAfterFailure(checkoutEmailHash, emailVerifyCode, normalizedIdemKey, consumeResult);
            throw new BusinessException(ErrorCode.IDEMPOTENCY_CONFLICT);
        } catch (RuntimeException ex) {
            restoreCheckoutAfterFailure(checkoutEmailHash, emailVerifyCode, normalizedIdemKey, consumeResult);
            throw ex;
        }
    }

    private boolean isUpstreamAvailable(SpecFulfillmentMethodEntity sfm) {
        if (sfm == null || sfm.getUpstreamChannelId() == null || sfm.getUpstreamSkuId() == null
                || sfm.getUpstreamSkuId().isBlank()) return false;
        UpstreamChannelEntity channel = upstreamChannelMapper.selectById(sfm.getUpstreamChannelId());
        if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) return false;
        UpstreamSkuCacheEntity sku = upstreamSkuCacheMapper.selectOne(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, sfm.getUpstreamChannelId())
                .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, sfm.getUpstreamSkuId()).last("LIMIT 1"));
        return sku != null && Integer.valueOf(1).equals(sku.getIsAvailable())
                && !"OUT_OF_STOCK".equalsIgnoreCase(sku.getStockStatus());
    }

    private void restoreCheckoutAfterFailure(String emailHash, String code, String idemKey,
            RedisGuardService.CheckoutCodeConsumeResult consumeResult) {
        if (consumeResult != null && consumeResult.newlyConsumed()) {
            redisGuardService.restoreCheckoutCodeIfAbsent(emailHash, code, consumeResult.remainingTtlSeconds(), idemKey);
        }
    }

    private static String redactOrderNo(String orderNo) {
        if (orderNo == null || orderNo.length() <= 6) return "***";
        return orderNo.substring(0, 3) + "***" + orderNo.substring(orderNo.length() - 3);
    }

    private static String redactPaymentNo(String paymentNo) {
        if (paymentNo == null || paymentNo.length() <= 6) return "***";
        return paymentNo.substring(0, 3) + "***" + paymentNo.substring(paymentNo.length() - 3);
    }

    private record ManualFieldsPrepared(
            String publicFieldsJson,
            String secretFieldsCiphertext,
            int secretKeyVersion) {}

    private ManualFieldsPrepared prepareManualFields(
            String requiredFieldsJson, Map<String, String> rawCustomerFields) {
        Map<String, String> submitted = rawCustomerFields == null ? Map.of() : rawCustomerFields;
        Map<String, String> publicFields = new LinkedHashMap<>();
        Map<String, String> secretFields = new LinkedHashMap<>();
        Set<String> handledKeys = new java.util.LinkedHashSet<>();

        List<Map<String, Object>> fieldDefs = parseRequiredFieldDefs(requiredFieldsJson);
        for (Map<String, Object> def : fieldDefs) {
            String key = def.get("key") == null ? "" : String.valueOf(def.get("key")).trim();
            if (key.isEmpty()) {
                continue;
            }
            handledKeys.add(key);
            String label = def.get("label") == null || String.valueOf(def.get("label")).isBlank()
                    ? key
                    : String.valueOf(def.get("label")).trim();
            boolean required = Boolean.TRUE.equals(def.get("required"));
            boolean secret = Boolean.TRUE.equals(def.get("secret"));
            String rawVal = submitted.get(key);
            String val = rawVal == null ? "" : rawVal.trim();
            if (required && val.isEmpty()) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, "请填写" + label);
            }
            if (!val.isEmpty()) {
                if (secret) {
                    secretFields.put(key, val);
                } else {
                    publicFields.put(key, val);
                }
            }
        }

        // 保留未在模板中声明但前端额外传入的非敏感补充字段
        for (Map.Entry<String, String> entry : submitted.entrySet()) {
            String key = entry.getKey() == null ? "" : entry.getKey().trim();
            if (key.isEmpty() || handledKeys.contains(key)) {
                continue;
            }
            String val = entry.getValue() == null ? "" : entry.getValue().trim();
            if (!val.isEmpty()) {
                publicFields.put(key, val);
            }
        }

        try {
            String publicJson = OBJECT_MAPPER.writeValueAsString(publicFields);
            String secretCiphertext = null;
            int keyVersion = (int) aesGcmCryptoService.keyVersion();
            if (!secretFields.isEmpty()) {
                String secretJson = OBJECT_MAPPER.writeValueAsString(secretFields);
                secretCiphertext = Base64.getEncoder().encodeToString(aesGcmCryptoService.encrypt(secretJson));
            }
            return new ManualFieldsPrepared(publicJson, secretCiphertext, keyVersion);
        } catch (Exception ex) {
            throw new IllegalStateException("Serialize or encrypt manual customer fields failed", ex);
        }
    }

    private static List<Map<String, Object>> parseRequiredFieldDefs(String json) {
        if (json == null || json.isBlank()) {
            return List.of();
        }
        try {
            return OBJECT_MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of();
        }
    }

    public Optional<BigDecimal> mockAmountByPaymentNo(String paymentNo) {
        PaymentRecordEntity record = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, paymentNo)
                .eq(PaymentRecordEntity::getChannelType, "AGGREGATE_PAY")
                .eq(PaymentRecordEntity::getProviderCode, "MOCK"));
        return Optional.ofNullable(record).map(PaymentRecordEntity::getAmount);
    }

    public Optional<BigDecimal> amountByPaymentNo(String paymentNo) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        PaymentRecordEntity record = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim())
                .last("LIMIT 1"));
        return Optional.ofNullable(record).map(PaymentRecordEntity::getAmount);
    }

    public Optional<String> orderNoByPaymentNo(String paymentNo) {
        if (paymentNo == null || paymentNo.isBlank()) {
            return Optional.empty();
        }
        PaymentRecordEntity record = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, paymentNo.trim())
                .last("LIMIT 1"));
        if (record == null) {
            return Optional.empty();
        }
        ShopOrderEntity order = shopOrderMapper.selectById(record.getOrderId());
        return Optional.ofNullable(order).map(ShopOrderEntity::getOrderNo);
    }

    public Detail detail(String orderNo) {
        ShopOrderEntity order = requireOrder(orderNo);
        PaymentRecordEntity latestPayment = findLatestPayment(order.getId());
        PaymentMethodEntity pm = paymentMethodMapper.selectById(order.getPaymentMethodId());
        PaymentProofEntity latestProofEntity = paymentProofMapper.selectOne(
                new LambdaQueryWrapper<PaymentProofEntity>()
                        .eq(PaymentProofEntity::getOrderId, order.getId())
                        .orderByDesc(PaymentProofEntity::getCreatedAt, PaymentProofEntity::getId)
                        .last("LIMIT 1"));
        LatestProofVO latestProof = latestProofEntity == null
                ? null
                : new LatestProofVO(
                        latestProofEntity.getReviewStatus(),
                        latestProofEntity.getRejectReason(),
                        latestProofEntity.getCreatedAt(),
                        latestProofEntity.getProofFileKey());
        OrderPaymentDetailVO paymentDetail = new OrderPaymentDetailVO(
                latestPayment == null ? "" : latestPayment.getPaymentNo(),
                latestPayment == null ? "" : latestPayment.getChannelType(),
                pm == null || pm.getSubChannel() == null ? "" : pm.getSubChannel(),
                latestPayment == null ? "" : latestPayment.getPayUrl(),
                null,
                pm == null || pm.getDescription() == null ? "" : pm.getDescription(),
                latestProof);
        DeliveryGuideVO deliveryGuide = new DeliveryGuideVO(
                order.getRedeemUrlSnapshot() == null ? "" : order.getRedeemUrlSnapshot(),
                order.getRedeemBtnTextSnapshot() == null ? "" : order.getRedeemBtnTextSnapshot(),
                order.getRedeemGuideSnapshot() == null ? "" : order.getRedeemGuideSnapshot(),
                order.getDemoVideoUrlSnapshot() == null ? "" : order.getDemoVideoUrlSnapshot());
        return new Detail(
                order.getOrderNo(),
                LogMockMailSender.maskEmail(order.getEmail()),
                order.getProductNameSnapshot(),
                order.getSpecNameSnapshot(),
                order.getFulfillmentNameSnapshot(),
                order.getFulfillmentType(),
                formatMoney(order.getTotalAmount()),
                order.getCurrency(),
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                paymentDetail,
                deliveryGuide,
                order.getProofSubmittedAt(),
                order.getVoucherViewedAt(),
                order.getDeliveryEmailSentAt(),
                "DELIVERED".equals(order.getFulfillmentStatus()),
                order.getExpiredAt(),
                order.getCreatedAt(),
                resolveOrderRedeemMode(order),
                order.getPaidAt());
    }

    public Status status(String orderNo) {
        return status(orderNo, true);
    }

    /**
     * 查询支付与履约状态（ADR-08：未付款聚合支付订单按 Redis 5 秒冷却自动主动查单兜底，事务外调用网关）。
     */
    public Status status(String orderNo, boolean allowActiveSync) {
        ShopOrderEntity order = requireOrder(orderNo);
        PaymentRecordEntity latestPayment = findLatestPayment(order.getId());
        int cooldownRemaining = 0;

        if ("PENDING_PAYMENT".equals(order.getOrderStatus())
                && latestPayment != null
                && "AGGREGATE_PAY".equals(latestPayment.getChannelType())) {
            String paymentNo = latestPayment.getPaymentNo();
            if (allowActiveSync) {
                boolean acquired = redisGuardService.tryAcquirePaySyncCooldown(paymentNo, PAY_SYNC_COOLDOWN);
                if (acquired) {
                    Optional<PaymentGatewayAdapter> adapterOpt =
                            paymentGatewayRegistry.find(latestPayment.getProviderCode());
                    if (adapterOpt.isPresent()) {
                        // 严禁在 @Transactional 内调外部网关；此处在事务外主动查单
                        PaymentQuery query = adapterOpt.get().query(paymentNo);
                        if (query != null && query.querySucceeded() && query.paid() && query.paidAmount() != null) {
                            paymentConfirmService.confirm(
                                    paymentNo, query.paidAmount(), query.channelTradeNo(), "SYNC");
                            order = requireOrder(orderNo);
                        }
                    }
                }
            }
            if ("PENDING_PAYMENT".equals(order.getOrderStatus())) {
                cooldownRemaining = redisGuardService.getPaySyncCooldownRemainingSec(paymentNo);
            }
        }

        return new Status(
                order.getOrderNo(),
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                order.getProofSubmittedAt(),
                order.getVoucherViewedAt(),
                order.getDeliveryEmailSentAt(),
                order.getExpiredAt(),
                "DELIVERED".equals(order.getFulfillmentStatus()),
                cooldownRemaining);
    }

    public Reveal reveal(String orderNo) {
        ShopOrderEntity order = requireOrder(orderNo);
        if (!"DELIVERED".equals(order.getFulfillmentStatus())) {
            throw new BusinessException(ErrorCode.INVALID_ORDER_STATE, "订单尚未完成发货");
        }
        String deliveredText;
        if ("VOUCHER".equals(order.getFulfillmentType())) {
            VoucherCodeEntity voucher = voucherCodeMapper.selectOne(new LambdaQueryWrapper<VoucherCodeEntity>()
                    .eq(VoucherCodeEntity::getOrderId, order.getId())
                    .eq(VoucherCodeEntity::getStatus, "DELIVERED")
                    .last("LIMIT 1"));
            if (voucher != null) deliveredText = voucherInventoryService.decryptVoucherCode(voucher);
            else {
                UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId()).eq(UpstreamFulfillmentRecordEntity::getStatus, "SUCCEEDED").last("LIMIT 1"));
                if (rec == null || rec.getCodeCiphertext() == null) throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "未找到已分配卡密");
                deliveredText = upstreamChannelService.decryptFulfillmentCode(rec);
            }
            shopOrderMapper.markVoucherViewedIfNull(order.getId(), Instant.now());
        } else if ("UPSTREAM_API".equals(order.getFulfillmentType())) {
            UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                    new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                            .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId())
                            .eq(UpstreamFulfillmentRecordEntity::getStatus, "SUCCEEDED")
                            .last("LIMIT 1"));
            if (rec == null || rec.getCodeCiphertext() == null) {
                throw new BusinessException(ErrorCode.FULFILLMENT_FAILED, "未找到已分配卡密");
            }
            deliveredText = upstreamChannelService.decryptFulfillmentCode(rec);
            shopOrderMapper.markVoucherViewedIfNull(order.getId(), Instant.now());
        } else {
            ManualWorkOrderEntity workOrder = manualWorkOrderMapper.selectOne(
                    new LambdaQueryWrapper<ManualWorkOrderEntity>()
                            .eq(ManualWorkOrderEntity::getOrderId, order.getId())
                            .last("LIMIT 1"));
            deliveredText = workOrder == null ? "" : workOrder.getResultMessage();
        }
        return new Reveal(
                order.getOrderNo(),
                deliveredText,
                new DeliveryGuideVO(
                        order.getRedeemUrlSnapshot() == null ? "" : order.getRedeemUrlSnapshot(),
                        order.getRedeemBtnTextSnapshot() == null ? "" : order.getRedeemBtnTextSnapshot(),
                        order.getRedeemGuideSnapshot() == null ? "" : order.getRedeemGuideSnapshot(),
                        order.getDemoVideoUrlSnapshot() == null ? "" : order.getDemoVideoUrlSnapshot()),
                resolveOrderRedeemMode(order));
    }

    private void requireUpstreamSkuAvailable(SpecFulfillmentMethodEntity sfm) {
        if (sfm == null || sfm.getUpstreamChannelId() == null
                || sfm.getUpstreamSkuId() == null || sfm.getUpstreamSkuId().isBlank()) {
            throw new BusinessException(ErrorCode.OUT_OF_STOCK);
        }
        UpstreamChannelEntity channel = upstreamChannelMapper.selectById(sfm.getUpstreamChannelId());
        if (channel == null || !Integer.valueOf(1).equals(channel.getIsActive())) {
            throw new BusinessException(ErrorCode.OUT_OF_STOCK);
        }
        UpstreamSkuCacheEntity sku = upstreamSkuCacheMapper.selectOne(new LambdaQueryWrapper<UpstreamSkuCacheEntity>()
                .eq(UpstreamSkuCacheEntity::getChannelId, sfm.getUpstreamChannelId())
                .eq(UpstreamSkuCacheEntity::getUpstreamSkuId, sfm.getUpstreamSkuId())
                .last("LIMIT 1"));
        if (sku == null || !Integer.valueOf(1).equals(sku.getIsAvailable())
                || "OUT_OF_STOCK".equalsIgnoreCase(sku.getStockStatus())) {
            throw new BusinessException(ErrorCode.OUT_OF_STOCK);
        }
    }

    private String resolveOrderRedeemUrlSnapshot(
            ProductSpecEntity spec, FulfillmentMethodEntity fm, SpecFulfillmentMethodEntity sfm) {
        if (("UPSTREAM_API".equals(fm.getType()) || "VOUCHER".equals(fm.getType()))
                && sfm != null && sfm.getUpstreamChannelId() != null) {
            UpstreamChannelEntity channel = upstreamChannelMapper.selectById(sfm.getUpstreamChannelId());
            if (channel != null) {
                if ("IN_SITE_PROXY".equals(channel.getRedeemMode())) {
                    return "/redeem";
                }
                if (channel.getExternalRedeemUrl() != null && !channel.getExternalRedeemUrl().isBlank()) {
                    return channel.getExternalRedeemUrl().trim();
                }
            }
        }
        return spec.getRedeemUrl() == null ? "" : spec.getRedeemUrl();
    }

    private String resolveOrderRedeemMode(ShopOrderEntity order) {
        if (order == null || !("UPSTREAM_API".equals(order.getFulfillmentType()) || "VOUCHER".equals(order.getFulfillmentType()))) {
            return null;
        }
        if (order.getRedeemUrlSnapshot() != null) {
            String snap = order.getRedeemUrlSnapshot().trim();
            if (snap.startsWith("/redeem")) {
                return "IN_SITE_PROXY";
            }
            if (snap.startsWith("https://") || snap.startsWith("http://")) {
                return "EXTERNAL_WHITELABEL";
            }
        }
        UpstreamFulfillmentRecordEntity rec = upstreamFulfillmentRecordMapper.selectOne(
                new LambdaQueryWrapper<UpstreamFulfillmentRecordEntity>()
                        .eq(UpstreamFulfillmentRecordEntity::getOrderId, order.getId())
                        .last("LIMIT 1"));
        if (rec != null && rec.getChannelId() != null) {
            UpstreamChannelEntity ch = upstreamChannelMapper.selectById(rec.getChannelId());
            if (ch != null && ch.getRedeemMode() != null && !ch.getRedeemMode().isBlank()) {
                return ch.getRedeemMode();
            }
        }
        return "EXTERNAL_WHITELABEL";
    }

    public List<Summary> recentByOrderNos(List<String> orderNos) {
        if (orderNos == null || orderNos.isEmpty()) {
            return List.of();
        }
        List<ShopOrderEntity> rows = shopOrderMapper.selectList(new LambdaQueryWrapper<ShopOrderEntity>()
                .in(ShopOrderEntity::getOrderNo, orderNos)
                .orderByDesc(ShopOrderEntity::getCreatedAt, ShopOrderEntity::getId));
        List<Summary> result = new ArrayList<>();
        for (ShopOrderEntity row : rows) {
            result.add(toSummary(row));
        }
        return result;
    }

    public record CheckoutEmailCodeResponse(int cooldownSeconds, int expiresInSeconds) {}

    public CheckoutEmailCodeResponse sendCheckoutEmailCode(String email, String clientIp) {
        String normalized = normalizeEmail(email);
        if (!normalized.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "邮箱格式不正确");
        }
        String emailHash = checkoutEmailHash(normalized);
        if (redisGuardService.isCheckoutLocked(emailHash)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证失败次数过多，请稍后再试");
        }
        if (!redisGuardService.tryAcquireCheckoutSendCooldown(emailHash, CHECKOUT_SEND_COOLDOWN)) {
            int remaining = Math.max(1, redisGuardService.getCheckoutSendCooldownRemainingSec(emailHash));
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "该邮箱验证码发送过于频繁，请 " + remaining + " 秒后重试");
        }
        String normalizedIp = clientIp == null ? "" : clientIp.trim();
        if (!normalizedIp.isBlank() && !redisGuardService.allowCheckoutIpHourly(
                checkoutIpHash(normalizedIp), CHECKOUT_IP_HOURLY_LIMIT)) {
            redisGuardService.clearCheckoutSendCooldown(emailHash);
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "当前 IP 请求过于频繁，请稍后再试");
        }
        if (!redisGuardService.allowCheckoutEmailHourly(emailHash, CHECKOUT_EMAIL_HOURLY_LIMIT)) {
            redisGuardService.clearCheckoutSendCooldown(emailHash);
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "该邮箱每小时验证码发送次数已达上限");
        }
        String code = String.format("%06d", secureRandom.nextInt(1_000_000));
        redisGuardService.storeCheckoutCode(emailHash, code, CHECKOUT_CODE_TTL);
        MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(
                null, normalized, "ORDER_CHECKOUT_EMAIL_CODE", "【麻油夜宵AI小铺】下单验证码",
                "您的下单验证码为：" + code + "，10 分钟内有效，请勿泄露给他人。"));
        if (result != null && result.invalidRecipient()) {
            redisGuardService.deleteKey("checkout:code:" + emailHash);
            redisGuardService.clearCheckoutSendCooldown(emailHash);
            throw new BusinessException(ErrorCode.INVALID_PARAM, "邮箱地址无效或不受支持");
        }
        if (result == null || !result.success()) {
            redisGuardService.deleteKey("checkout:code:" + emailHash);
            redisGuardService.clearCheckoutSendCooldown(emailHash);
            throw new BusinessException(ErrorCode.INTERNAL_ERROR, "验证码发送失败，请稍后重试");
        }
        return new CheckoutEmailCodeResponse(60, 600);
    }

    public void sendCode(String email, String orderNo) {
        sendCode(email, orderNo, "");
    }

    public void sendCode(String email, String orderNo, String clientIp) {
        String normalized = normalizeEmail(email);
        if (!normalized.matches("^[^@\\s]+@[^@\\s]+\\.[^@\\s]+$")) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, "邮箱格式不正确");
        }
        String emailHash = recoveryEmailHash(normalized);
        if (redisGuardService.isRecoveryLocked(emailHash)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证失败次数过多，请稍后再试");
        }
        String normalizedIp = clientIp == null ? "" : clientIp.trim();
        if (!normalizedIp.isBlank()) {
            String ipHash = recoveryIpHash(normalizedIp);
            if (!redisGuardService.allowRecoveryIpHourly(ipHash, RECOVERY_IP_HOURLY_LIMIT)) {
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "当前 IP 请求过于频繁，请稍后再试");
            }
        }
        if (!redisGuardService.tryAcquireRecoverySendCooldown(emailHash, RECOVERY_SEND_COOLDOWN)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证码发送过于频繁，请 60 秒后重试");
        }
        if (!redisGuardService.allowRecoveryEmailHourly(emailHash, RECOVERY_EMAIL_HOURLY_LIMIT)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "该邮箱每小时验证码发送次数已达上限");
        }

        String code = String.format("%06d", secureRandom.nextInt(1_000_000));
        String codeKey = recoveryCodeKey(emailHash, orderNo);
        redisGuardService.storeRecoveryCode(codeKey, code, RECOVERY_CODE_TTL);

        // 统一发信（脱敏 Mock 发送器绝不记录明文验证码）；不泄露邮箱是否下过单
        MailSender.MailSendResult result = mailSender.send(new MailSender.MailMessage(
                null,
                normalized,
                "ORDER_RECOVERY_CODE",
                "【麻油夜宵AI小铺】订单找回验证码",
                "您的订单找回验证码为：" + code + "，10 分钟内有效，请勿泄露给他人。"));
        if (result != null && result.invalidRecipient()) {
            redisGuardService.deleteRecoveryCode(codeKey);
            redisGuardService.deleteKey("recovery:cd:" + emailHash);
            throw new BusinessException(ErrorCode.INVALID_PARAM, "邮箱地址无效或不受支持");
        }
    }

    public List<Summary> verifyCode(String email, String code, String orderNo) {
        String normalized = normalizeEmail(email);
        String emailHash = recoveryEmailHash(normalized);
        if (redisGuardService.isRecoveryLocked(emailHash)) {
            throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "验证失败次数过多，已临时锁定");
        }
        String codeKey = recoveryCodeKey(emailHash, orderNo);
        // Lua 原子比对并一次性删除验证码，彻底消除并发双成功窗口
        boolean consumed = redisGuardService.consumeRecoveryCodeIfMatches(codeKey, code);
        if (!consumed) {
            long failures = redisGuardService.recordRecoveryFailure(
                    emailHash, RECOVERY_MAX_FAILURES, RECOVERY_LOCK_DURATION);
            if (failures >= RECOVERY_MAX_FAILURES) {
                throw new BusinessException(ErrorCode.TOO_MANY_REQUESTS, "连续验证失败 5 次，已临时锁定");
            }
            throw new BusinessException(ErrorCode.INVALID_VERIFY_CODE);
        }

        // 清空历史失败计数与锁定状态
        redisGuardService.clearRecoveryState(emailHash, codeKey);

        List<ShopOrderEntity> rows = shopOrderMapper.selectRecentByEmail(
                normalized, orderNo == null ? null : orderNo.trim(), 20);
        List<Summary> result = new ArrayList<>();
        for (ShopOrderEntity row : rows) {
            result.add(toSummary(row));
        }
        return result;
    }

    public String checkoutEmailHash(String normalizedEmail) {
        return hmacBlindIndexService.hashNormalizedCode("checkout:" + normalizeEmail(normalizedEmail));
    }

    public String checkoutIpHash(String clientIp) {
        return hmacBlindIndexService.hashNormalizedCode("checkout-ip:" + (clientIp == null ? "" : clientIp.trim()));
    }

    public String recoveryEmailHash(String normalizedEmail) {
        return hmacBlindIndexService.hashNormalizedCode("recovery:" + normalizeEmail(normalizedEmail));
    }

    public String recoveryIpHash(String clientIp) {
        return hmacBlindIndexService.hashNormalizedCode("recovery-ip:" + (clientIp == null ? "" : clientIp.trim()));
    }

    public String recoveryCodeKey(String emailHash, String orderNo) {
        String suffix = (orderNo == null || orderNo.isBlank()) ? "ALL" : orderNo.trim();
        return emailHash + ":" + suffix;
    }

    private Optional<CreateResponse> findMatchingExistingByIdempotencyKey(
            String idempotencyKey,
            String email,
            Long specId,
            Long fulfillmentMethodId,
            Long paymentMethodId,
            int quantity) {
        ShopOrderEntity existing = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getIdempotencyKey, idempotencyKey)
                .last("LIMIT 1"));
        if (existing == null) {
            return Optional.empty();
        }
        boolean paramsMatch = email.equals(existing.getEmail())
                && specId.equals(existing.getSpecId())
                && fulfillmentMethodId.equals(existing.getFulfillmentMethodId())
                && paymentMethodId.equals(existing.getPaymentMethodId())
                && Integer.valueOf(quantity).equals(existing.getQuantity());
        if (!paramsMatch || !"PENDING_PAYMENT".equals(existing.getOrderStatus())) {
            throw new BusinessException(ErrorCode.IDEMPOTENCY_CONFLICT);
        }
        PaymentRecordEntity payment = findLatestPayment(existing.getId());
        PaymentMethodEntity pm = paymentMethodMapper.selectById(existing.getPaymentMethodId());
        String subChannel = pm == null ? "" : pm.getSubChannel();
        return Optional.of(toCreateResponse(existing, payment, subChannel));
    }

    private PaymentRecordEntity findLatestPayment(Long orderId) {
        return paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getOrderId, orderId)
                .orderByDesc(PaymentRecordEntity::getId)
                .last("LIMIT 1"));
    }

    private ShopOrderEntity requireOrder(String orderNo) {
        if (orderNo == null || orderNo.isBlank()) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        ShopOrderEntity order = shopOrderMapper.selectOne(new LambdaQueryWrapper<ShopOrderEntity>()
                .eq(ShopOrderEntity::getOrderNo, orderNo.trim())
                .last("LIMIT 1"));
        if (order == null) {
            throw new BusinessException(ErrorCode.ORDER_NOT_FOUND);
        }
        return order;
    }

    private String providerFor(PaymentMethodEntity method) {
        if ("AGGREGATE_PAY".equals(method.getChannelType()) && paymentGatewayRegistry.find("MOCK").isPresent()) {
            return "MOCK";
        }
        return method.getProviderCode() == null ? "" : method.getProviderCode();
    }

    public Optional<PaymentCreateResult> buildZPayCheckoutForm(String paymentNo) {
        if (paymentNo == null || !paymentNo.trim().matches("^\\d{24}$")) {
            return Optional.empty();
        }
        String trimmed = paymentNo.trim();
        PaymentRecordEntity payment = paymentRecordMapper.selectOne(new LambdaQueryWrapper<PaymentRecordEntity>()
                .eq(PaymentRecordEntity::getPaymentNo, trimmed)
                .eq(PaymentRecordEntity::getChannelType, "AGGREGATE_PAY")
                .eq(PaymentRecordEntity::getProviderCode, "ZPAY")
                .eq(PaymentRecordEntity::getStatus, "PENDING")
                .last("LIMIT 1"));
        if (payment == null) {
            return Optional.empty();
        }
        ShopOrderEntity order = shopOrderMapper.selectById(payment.getOrderId());
        if (order == null
                || !"PENDING_PAYMENT".equals(order.getOrderStatus())
                || (order.getExpiredAt() != null && !order.getExpiredAt().isAfter(Instant.now()))) {
            return Optional.empty();
        }
        ZPayGatewayAdapter zpay = paymentGatewayRegistry.zpay();
        if ("MAPI".equalsIgnoreCase(zpay.config().checkoutMode())) {
            return Optional.empty();
        }
        PaymentMethodEntity pm = paymentMethodMapper.selectById(payment.getPaymentMethodId());
        String subChannel = pm == null ? "ALIPAY" : pm.getSubChannel();
        String subject = order.getSpecNameSnapshot() == null || order.getSpecNameSnapshot().isBlank()
                ? order.getOrderNo()
                : order.getSpecNameSnapshot();
        return Optional.of(zpay.createPayment(new PaymentRequest(
                payment.getPaymentNo(),
                payment.getAmount(),
                subject,
                subChannel,
                callbackBaseUrl + "/api/callbacks/zpay",
                callbackBaseUrl + "/api/callbacks/zpay/return",
                order.getClientIp() == null || order.getClientIp().isBlank() ? "127.0.0.1" : order.getClientIp(),
                order.getOrderNo())));
    }

    private String resolvePayUrl(
            PaymentMethodEntity pm,
            String paymentNo,
            BigDecimal amount,
            String specName,
            String clientIp,
            String orderNo) {
        if ("MANUAL_QR".equals(pm.getChannelType())) {
            return "";
        }
        Optional<PaymentGatewayAdapter> adapterOpt = paymentGatewayRegistry.find(providerFor(pm));
        if (adapterOpt.isEmpty()) {
            return "";
        }
        String providerSlug = providerFor(pm).toLowerCase(Locale.ROOT);
        PaymentCreateResult created = adapterOpt.get().createPayment(new PaymentRequest(
                paymentNo,
                amount,
                specName,
                pm.getSubChannel(),
                callbackBaseUrl + "/api/callbacks/" + providerSlug,
                callbackBaseUrl + "/api/callbacks/" + providerSlug + "/return",
                clientIp == null || clientIp.isBlank() ? "127.0.0.1" : clientIp,
                orderNo));
        if ("ZPAY".equalsIgnoreCase(created.providerCode())
                && "SUBMIT_POST".equalsIgnoreCase(created.checkoutMode())
                && created.formFields() != null
                && !created.formFields().isEmpty()) {
            return callbackBaseUrl + "/api/shop/payments/" + paymentNo + "/checkout";
        }
        return created.actionUrl();
    }

    private CreateResponse toCreateResponse(
            ShopOrderEntity order, PaymentRecordEntity payment, String subChannel) {
        String accessToken = orderTokenService.issueAccessToken(order.getOrderNo());
        Payment paymentVo = payment == null
                ? new Payment("", "", subChannel == null ? "" : subChannel, "", null)
                : new Payment(
                        payment.getPaymentNo(),
                        payment.getChannelType(),
                        subChannel == null ? "" : subChannel,
                        payment.getPayUrl(),
                        null);
        return new CreateResponse(
                order.getOrderNo(),
                accessToken,
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                formatMoney(order.getTotalAmount()),
                order.getCurrency(),
                paymentVo,
                order.getExpiredAt());
    }

    private Summary toSummary(ShopOrderEntity order) {
        return new Summary(
                order.getOrderNo(),
                orderTokenService.issueAccessToken(order.getOrderNo()),
                order.getProductNameSnapshot(),
                order.getSpecNameSnapshot(),
                order.getFulfillmentNameSnapshot(),
                order.getFulfillmentType(),
                formatMoney(order.getTotalAmount()),
                order.getCurrency(),
                order.getOrderStatus(),
                order.getPaymentStatus(),
                order.getFulfillmentStatus(),
                order.getCreatedAt(),
                order.getExpiredAt(),
                order.getProofSubmittedAt(),
                order.getVoucherViewedAt(),
                order.getDeliveryEmailSentAt(),
                "DELIVERED".equals(order.getFulfillmentStatus()));
    }

    private String generateOrderNo() {
        StringBuilder suffix = new StringBuilder(10);
        for (int i = 0; i < 10; i++) {
            suffix.append(ORDER_NO_ALPHABET.charAt(secureRandom.nextInt(ORDER_NO_ALPHABET.length())));
        }
        return "ORD" + ORDER_DATE.format(Instant.now()) + suffix;
    }

    private static Long parsePositiveId(String raw, String fieldName) {
        if (raw == null || raw.isBlank()) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 不能为空");
        }
        try {
            long val = Long.parseLong(raw.trim());
            if (val <= 0) {
                throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 非法");
            }
            return val;
        } catch (NumberFormatException ex) {
            throw new BusinessException(ErrorCode.INVALID_PARAM, fieldName + " 非法");
        }
    }

    private static String normalizeEmail(String email) {
        return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
    }

    private static String formatMoney(BigDecimal amount) {
        return amount == null ? "0.00" : amount.setScale(2, RoundingMode.HALF_UP).toPlainString();
    }
}

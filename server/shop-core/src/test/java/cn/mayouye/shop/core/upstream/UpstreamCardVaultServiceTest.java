package cn.mayouye.shop.core.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import cn.mayouye.shop.common.BusinessException;
import cn.mayouye.shop.common.ErrorCode;
import cn.mayouye.shop.core.admin.AdminAuditService;
import cn.mayouye.shop.core.admin.AdminInventoryService;
import cn.mayouye.shop.core.inventory.VoucherInventoryService;
import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.persistence.entity.ShopOrderEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamChannelEntity;
import cn.mayouye.shop.infra.persistence.entity.UpstreamFulfillmentRecordEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherPoolEntity;
import cn.mayouye.shop.infra.persistence.mapper.ShopOrderMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamChannelMapper;
import cn.mayouye.shop.infra.persistence.mapper.UpstreamFulfillmentRecordMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherPoolMapper;
import cn.mayouye.shop.infra.upstream.DujiaoNextProtocolClient;
import java.math.BigDecimal;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.SimpleTransactionStatus;

/** 上游出卡台账离线单测（覆盖列表汇总、核销态同步、fail-closed 回收、暴露确认、防重幂等与安全导出）。 */
class UpstreamCardVaultServiceTest {

    private UpstreamFulfillmentRecordMapper recordMapper;
    private ShopOrderMapper orderMapper;
    private UpstreamChannelMapper channelMapper;
    private VoucherPoolMapper poolMapper;
    private UpstreamChannelService channelService;
    private DujiaoNextProtocolClient protocolClient;
    private VoucherInventoryService voucherInventoryService;
    private AdminInventoryService adminInventoryService;
    private AesGcmCryptoService crypto;
    private AdminAuditService auditService;
    private UpstreamCardVaultService service;

    @BeforeEach
    void setUp() {
        recordMapper = mock(UpstreamFulfillmentRecordMapper.class);
        orderMapper = mock(ShopOrderMapper.class);
        channelMapper = mock(UpstreamChannelMapper.class);
        poolMapper = mock(VoucherPoolMapper.class);
        channelService = mock(UpstreamChannelService.class);
        protocolClient = mock(DujiaoNextProtocolClient.class);
        voucherInventoryService = mock(VoucherInventoryService.class);
        adminInventoryService = mock(AdminInventoryService.class);
        auditService = mock(AdminAuditService.class);
        crypto = new AesGcmCryptoService("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8), 1);

        PlatformTransactionManager txMgr = new PlatformTransactionManager() {
            @Override
            public TransactionStatus getTransaction(TransactionDefinition definition) {
                return new SimpleTransactionStatus();
            }

            @Override
            public void commit(TransactionStatus status) {}

            @Override
            public void rollback(TransactionStatus status) {}
        };

        service = new UpstreamCardVaultService(
                recordMapper,
                orderMapper,
                channelMapper,
                poolMapper,
                channelService,
                protocolClient,
                voucherInventoryService,
                adminInventoryService,
                crypto,
                auditService,
                txMgr);
    }

    @Test
    void listComputesExposureSummaryAndFiltersAccurately() {
        UpstreamFulfillmentRecordEntity safeRec = buildRecord(1L, 101L, "ORD-SAFE", "OC-SAFE-1111", "UNUSED_FRESH", new BigDecimal("54.50"));
        UpstreamFulfillmentRecordEntity exposedRec = buildRecord(2L, 102L, "ORD-EXPOSED", "OC-EXP-2222", "REDEEMED_SUCCEEDED", new BigDecimal("105.00"));

        ShopOrderEntity refundedSafeOrder = buildOrder(101L, "ORD-SAFE", "REFUNDED", "REFUNDED", "PROCESSING", null, null);
        ShopOrderEntity deliveredOrder = buildOrder(102L, "ORD-EXPOSED", "COMPLETED", "PAID", "DELIVERED", Instant.now(), Instant.now());

        UpstreamChannelEntity ch = buildChannel(10L, "主供货渠道 A");

        when(recordMapper.selectList(any())).thenReturn(List.of(safeRec, exposedRec));
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of(refundedSafeOrder, deliveredOrder));
        when(channelMapper.selectBatchIds(anyCollection())).thenReturn(List.of(ch));

        var page = service.list(null, null, null, true, null, null, null, 1, 20);
        assertEquals(2L, page.summary().totalCards());
        assertEquals("159.50", page.summary().totalCostAmount());
        assertEquals(1L, page.summary().safeRecyclableCount());
        assertEquals("54.50", page.summary().safeRecyclableAmount());
        assertEquals(1L, page.summary().redeemedCount());
        assertEquals(50.0, page.summary().redeemRate());

        // recyclableOnly=true filters out REDEEMED_SUCCEEDED (BLOCKED)
        assertEquals(1L, page.total());
        assertEquals("ORD-SAFE", page.items().get(0).orderNo());
        assertEquals("UNDELIVERED_SAFE", page.items().get(0).deliveryCategory());
        assertEquals("SAFE_RECYCLABLE", page.items().get(0).recycleEligibility());
        assertFalse(page.items().get(0).exposedToBuyer());
    }

    @Test
    void syncStatusBatchesByChannelAndPersistsNormalizedStages() {
        UpstreamFulfillmentRecordEntity rec = buildRecord(1L, 101L, "ORD-1", "OC-SYNC-9999", "UNKNOWN", new BigDecimal("27.00"));
        UpstreamChannelEntity ch = buildChannel(10L, "主供货渠道 A");
        when(recordMapper.selectList(any())).thenReturn(List.of(rec));
        when(channelMapper.selectById(10L)).thenReturn(ch);
        when(channelService.decryptCredentials(ch)).thenReturn(new UpstreamChannelService.UpstreamCredentials("k", "s"));
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of());
        when(channelMapper.selectBatchIds(anyCollection())).thenReturn(List.of(ch));

        @SuppressWarnings("unchecked")
        HttpResponse<String> httpResp = mock(HttpResponse.class);
        when(httpResp.statusCode()).thenReturn(200);
        when(httpResp.body()).thenReturn(
                "{\"ok\":true,\"cards\":[{\"code\":\"OC-SYNC-9999\",\"stage\":\"redeemed_succeeded\",\"maskedTargetEmail\":\"bu***@example.com\"}]}");
        when(protocolClient.redeem(eq("https://upstream.example.com"), eq("k"), eq("s"), anyString()))
                .thenReturn(httpResp);

        var res = service.syncStatus(new UpstreamCardVaultService.CardStatusSyncRequest(List.of("1"), null, 50), 9L, "127.0.0.1");
        assertEquals(1, res.requestedCount());
        assertEquals(1, res.syncedCount());
        assertEquals(0, res.failedCount());
        assertEquals("REDEEMED_SUCCEEDED", rec.getUpstreamRedeemStage());
        assertEquals("bu***@example.com", rec.getUpstreamRedeemEmail());
        assertNotNull(rec.getUpstreamStageSyncedAt());
        verify(recordMapper).updateById(rec);
    }

    @Test
    void recycleFailsClosedWhenUpstreamShowsRedeemedOrUnreachable() {
        UpstreamFulfillmentRecordEntity rec = buildRecord(1L, 101L, "ORD-1", "OC-USED-1", "UNKNOWN", new BigDecimal("105.00"));
        UpstreamChannelEntity ch = buildChannel(10L, "主供货渠道 A");
        VoucherPoolEntity pool = buildPool(20L, "ChatGPT Plus 本地池");

        when(poolMapper.selectById(20L)).thenReturn(pool);
        when(recordMapper.selectById(1L)).thenReturn(rec);
        when(channelMapper.selectById(10L)).thenReturn(ch);
        when(channelService.decryptCredentials(ch)).thenReturn(new UpstreamChannelService.UpstreamCredentials("k", "s"));

        // Case 1: upstream reports redeemed_succeeded -> blocked
        @SuppressWarnings("unchecked")
        HttpResponse<String> usedResp = mock(HttpResponse.class);
        when(usedResp.statusCode()).thenReturn(200);
        when(usedResp.body()).thenReturn("{\"ok\":true,\"cards\":[{\"code\":\"OC-USED-1\",\"stage\":\"redeemed_succeeded\"}]}");
        when(protocolClient.redeem(anyString(), anyString(), anyString(), anyString())).thenReturn(usedResp);

        BusinessException ex1 = assertThrows(
                BusinessException.class,
                () -> service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", false, false), 9L, "127.0.0.1"));
        assertEquals(ErrorCode.INVALID_ORDER_STATE, ex1.errorCode());
        assertEquals("REDEEMED_SUCCEEDED", rec.getUpstreamRedeemStage());
        verify(voucherInventoryService, never()).importVoucherCode(anyLong(), anyString(), anyString(), anyLong());

        // Case 2: upstream 503 unreachable -> fail-closed
        rec.setUpstreamRedeemStage("UNKNOWN");
        @SuppressWarnings("unchecked")
        HttpResponse<String> errResp = mock(HttpResponse.class);
        when(errResp.statusCode()).thenReturn(503);
        when(errResp.body()).thenReturn("{\"ok\":false}");
        when(protocolClient.redeem(anyString(), anyString(), anyString(), anyString())).thenReturn(errResp);

        BusinessException ex2 = assertThrows(
                BusinessException.class,
                () -> service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", false, false), 9L, "127.0.0.1"));
        assertEquals(ErrorCode.FULFILLMENT_FAILED, ex2.errorCode());
    }

    @Test
    void recycleRequiresExposureConfirmationAndEnforcesIdempotency() {
        UpstreamFulfillmentRecordEntity rec = buildRecord(1L, 101L, "ORD-EXP", "OC-FRESH-888", "UNUSED_FRESH", new BigDecimal("27.00"));
        ShopOrderEntity exposedOrder = buildOrder(101L, "ORD-EXP", "COMPLETED", "PAID", "DELIVERED", Instant.now(), null);
        UpstreamChannelEntity ch = buildChannel(10L, "主供货渠道 A");
        VoucherPoolEntity pool = buildPool(20L, "GO 本地池");

        when(poolMapper.selectById(20L)).thenReturn(pool);
        when(recordMapper.selectById(1L)).thenReturn(rec);
        when(recordMapper.selectByIdForUpdate(1L)).thenReturn(rec);
        when(orderMapper.selectById(101L)).thenReturn(exposedOrder);
        when(channelMapper.selectById(10L)).thenReturn(ch);
        when(channelService.decryptCredentials(ch)).thenReturn(new UpstreamChannelService.UpstreamCredentials("k", "s"));
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of(exposedOrder));
        when(channelMapper.selectBatchIds(anyCollection())).thenReturn(List.of(ch));
        when(poolMapper.selectBatchIds(anyCollection())).thenReturn(List.of(pool));

        @SuppressWarnings("unchecked")
        HttpResponse<String> unusedResp = mock(HttpResponse.class);
        when(unusedResp.statusCode()).thenReturn(200);
        when(unusedResp.body()).thenReturn("{\"ok\":true,\"cards\":[{\"code\":\"OC-FRESH-888\",\"stage\":\"unused_fresh\"}]}");
        when(protocolClient.redeem(anyString(), anyString(), anyString(), anyString())).thenReturn(unusedResp);

        // Exposed without confirmExposedRisk=true -> rejected
        BusinessException noConfirm = assertThrows(
                BusinessException.class,
                () -> service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", false, false), 9L, "127.0.0.1"));
        assertEquals(ErrorCode.INVALID_PARAM, noConfirm.errorCode());

        // With confirmExposedRisk=true & autoFulfill=true -> succeeds & wakes backorders
        VoucherCodeEntity imported = new VoucherCodeEntity();
        imported.setId(500L);
        when(voucherInventoryService.importVoucherCode(20L, "RECYCLE-ORD-EXP", "OC-FRESH-888", 9L)).thenReturn(imported);
        when(adminInventoryService.wakeUpOutOfStockOrders(pool, 9L)).thenReturn(1);

        var okRes = service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", true, true), 9L, "127.0.0.1");
        assertEquals("500", okRes.recycledVoucherId());
        assertEquals(1, okRes.autoFulfilledOrderCount());
        assertNotNull(rec.getRecycledAt());

        // Second recycle attempt -> rejected idempotently with INVALID_ORDER_STATE
        BusinessException second = assertThrows(
                BusinessException.class,
                () -> service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", true, false), 9L, "127.0.0.1"));
        assertEquals(ErrorCode.INVALID_ORDER_STATE, second.errorCode());
    }

    @Test
    void recycleMapsDuplicateKeyToConflictError() {
        UpstreamFulfillmentRecordEntity rec = buildRecord(1L, 101L, "ORD-DUP", "OC-DUP-1", "UNUSED_FRESH", new BigDecimal("27.00"));
        rec.setSourceType("MANUAL_RESCUE");
        rec.setChannelId(null);
        VoucherPoolEntity pool = buildPool(20L, "本地池");
        ShopOrderEntity safeOrder = buildOrder(101L, "ORD-DUP", "REFUNDED", "REFUNDED", "PROCESSING", null, null);

        when(poolMapper.selectById(20L)).thenReturn(pool);
        when(recordMapper.selectById(1L)).thenReturn(rec);
        when(recordMapper.selectByIdForUpdate(1L)).thenReturn(rec);
        when(orderMapper.selectById(101L)).thenReturn(safeOrder);
        when(voucherInventoryService.importVoucherCode(anyLong(), anyString(), anyString(), anyLong()))
                .thenThrow(new DuplicateKeyException("dup"));

        BusinessException ex = assertThrows(
                BusinessException.class,
                () -> service.recycle(1L, new UpstreamCardVaultService.RecycleRequest("20", false, false), 9L, "127.0.0.1"));
        assertEquals(ErrorCode.INVALID_ORDER_STATE, ex.errorCode());
    }

    @Test
    void exportEnforcesReasonHardFiltersPlaintextAndNeutralizesCsvFormulas() {
        UpstreamFulfillmentRecordEntity safeRec = buildRecord(1L, 101L, "=ORD-SAFE", "+OC-SAFE-1111", "UNUSED_FRESH", new BigDecimal("54.50"));
        UpstreamFulfillmentRecordEntity exposedRec = buildRecord(2L, 102L, "ORD-EXPOSED", "OC-EXPOSED-SECRET", "UNUSED_FRESH", new BigDecimal("105.00"));
        ShopOrderEntity safeOrder = buildOrder(101L, "=ORD-SAFE", "REFUNDED", "REFUNDED", "PROCESSING", null, null);
        ShopOrderEntity exposedOrder = buildOrder(102L, "ORD-EXPOSED", "COMPLETED", "PAID", "DELIVERED", Instant.now(), null);

        when(recordMapper.selectList(any())).thenReturn(List.of(safeRec, exposedRec));
        when(orderMapper.selectBatchIds(anyCollection())).thenReturn(List.of(safeOrder, exposedOrder));
        when(channelMapper.selectBatchIds(anyCollection())).thenReturn(List.of(buildChannel(10L, "主供货渠道 A")));

        // Short reason rejected
        assertThrows(
                BusinessException.class,
                () -> service.export(
                        new UpstreamCardVaultService.ExportRequest("PLAINTEXT_UNDELIVERED", "短原因", null, null, null, null, null, null, null),
                        9L,
                        "127.0.0.1"));

        // Plaintext export includes ONLY undelivered safe record and neutralizes leading = / + formula cells
        byte[] bytes = service.export(
                new UpstreamCardVaultService.ExportRequest("PLAINTEXT_UNDELIVERED", "退款拦截留存核对与安全备份", null, null, null, null, null, null, null),
                9L,
                "127.0.0.1");
        String csv = new String(bytes, StandardCharsets.UTF_8);
        assertTrue(csv.startsWith("\uFEFF"));
        assertTrue(csv.contains("\"'=ORD-SAFE\""));
        assertTrue(csv.contains("\"'+OC-SAFE-1111\""));
        assertFalse(csv.contains("OC-EXPOSED-SECRET"));
        assertFalse(csv.contains("ORD-EXPOSED"));
    }

    private UpstreamFulfillmentRecordEntity buildRecord(
            Long id, Long orderId, String orderNo, String plainCode, String stage, BigDecimal cost) {
        UpstreamFulfillmentRecordEntity r = new UpstreamFulfillmentRecordEntity();
        r.setId(id);
        r.setOrderId(orderId);
        r.setOrderNo(orderNo);
        r.setChannelId(10L);
        r.setUpstreamOrderId("UP-" + id);
        r.setUpstreamSkuId("10001");
        r.setSourceType("UPSTREAM_API");
        r.setStatus("SUCCEEDED");
        r.setActualCostPrice(cost);
        r.setCodeCiphertext(crypto.encrypt(plainCode));
        r.setCodeMask(UpstreamChannelService.maskCode(plainCode));
        r.setUpstreamRedeemStage(stage);
        r.setUpstreamRedeemEmail("");
        r.setUpstreamRedeemNote("");
        r.setCreatedAt(Instant.now());
        r.setSucceededAt(Instant.now());
        return r;
    }

    private ShopOrderEntity buildOrder(
            Long id, String orderNo, String orderStatus, String payStatus, String fulfillStatus,
            Instant viewedAt, Instant emailSentAt) {
        ShopOrderEntity o = new ShopOrderEntity();
        o.setId(id);
        o.setOrderNo(orderNo);
        o.setSpecId(301L);
        o.setProductNameSnapshot("ChatGPT Plus");
        o.setSpecNameSnapshot("PH 月付");
        o.setOrderStatus(orderStatus);
        o.setPaymentStatus(payStatus);
        o.setFulfillmentStatus(fulfillStatus);
        o.setVoucherViewedAt(viewedAt);
        o.setDeliveryEmailSentAt(emailSentAt);
        return o;
    }

    private UpstreamChannelEntity buildChannel(Long id, String name) {
        UpstreamChannelEntity c = new UpstreamChannelEntity();
        c.setId(id);
        c.setName(name);
        c.setBaseUrl("https://upstream.example.com");
        c.setBalanceCurrency("CNY");
        c.setIsActive(1);
        return c;
    }

    private VoucherPoolEntity buildPool(Long id, String name) {
        VoucherPoolEntity p = new VoucherPoolEntity();
        p.setId(id);
        p.setSpecId(301L);
        p.setName(name);
        p.setStatus("ACTIVE");
        return p;
    }
}

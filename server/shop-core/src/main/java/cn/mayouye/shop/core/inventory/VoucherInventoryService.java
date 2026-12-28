package cn.mayouye.shop.core.inventory;

import cn.mayouye.shop.infra.crypto.AesGcmCryptoService;
import cn.mayouye.shop.infra.crypto.HmacBlindIndexService;
import cn.mayouye.shop.infra.persistence.entity.InventoryLogEntity;
import cn.mayouye.shop.infra.persistence.entity.VoucherCodeEntity;
import cn.mayouye.shop.infra.persistence.mapper.InventoryLogMapper;
import cn.mayouye.shop.infra.persistence.mapper.VoucherCodeMapper;
import java.time.Instant;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * 卡密加密入库、盲索引去重与实时解密服务（严禁落明文卡密或打明文日志）。
 */
@Service
public class VoucherInventoryService {

    private final VoucherCodeMapper voucherCodeMapper;
    private final InventoryLogMapper inventoryLogMapper;
    private final AesGcmCryptoService aesGcmCryptoService;
    private final HmacBlindIndexService hmacBlindIndexService;

    public VoucherInventoryService(
            VoucherCodeMapper voucherCodeMapper,
            InventoryLogMapper inventoryLogMapper,
            AesGcmCryptoService aesGcmCryptoService,
            HmacBlindIndexService hmacBlindIndexService) {
        this.voucherCodeMapper = voucherCodeMapper;
        this.inventoryLogMapper = inventoryLogMapper;
        this.aesGcmCryptoService = aesGcmCryptoService;
        this.hmacBlindIndexService = hmacBlindIndexService;
    }

    @Transactional
    public VoucherCodeEntity importVoucherCode(
            Long poolId, String batchNo, String rawCode, Long operatorId) {
        if (poolId == null || rawCode == null || rawCode.isBlank()) {
            throw new IllegalArgumentException("poolId and rawCode must not be blank");
        }
        String normalized = rawCode.trim();
        Instant now = Instant.now();

        VoucherCodeEntity entity = new VoucherCodeEntity();
        entity.setPoolId(poolId);
        entity.setBatchNo(batchNo == null || batchNo.isBlank() ? "BATCH-DEFAULT" : batchNo.trim());
        entity.setCodeCiphertext(aesGcmCryptoService.encrypt(normalized));
        entity.setKeyVersion((int) aesGcmCryptoService.keyVersion());
        entity.setCodeHash(hmacBlindIndexService.hashNormalizedCode(normalized));
        entity.setStatus("AVAILABLE");
        entity.setCreatedAt(now);
        voucherCodeMapper.insert(entity);

        InventoryLogEntity log = new InventoryLogEntity();
        log.setPoolId(poolId);
        log.setVoucherCodeId(entity.getId());
        log.setAction("IMPORT");
        log.setBatchNo(entity.getBatchNo());
        log.setOperatorId(operatorId);
        log.setReason("voucher import");
        log.setCreatedAt(now);
        inventoryLogMapper.insert(log);

        return entity;
    }

    public String decryptVoucherCode(VoucherCodeEntity entity) {
        if (entity == null || entity.getCodeCiphertext() == null) {
            throw new IllegalArgumentException("Voucher ciphertext must not be null");
        }
        return aesGcmCryptoService.decrypt(entity.getCodeCiphertext());
    }

    public long countAvailable(Long poolId) {
        if (poolId == null) {
            return 0L;
        }
        return voucherCodeMapper.countAvailableByPoolId(poolId);
    }
}

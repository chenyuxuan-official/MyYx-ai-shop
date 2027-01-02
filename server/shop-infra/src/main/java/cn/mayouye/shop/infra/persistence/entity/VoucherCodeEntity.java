package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("voucher_code")
public class VoucherCodeEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long poolId;
    private String batchNo;
    private byte[] codeCiphertext;
    private Integer keyVersion;
    private String codeHash;

    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private String activeCodeHash;

    private String status;
    private Long orderId;
    private Long reservedOrderId;
    private Instant reservedUntil;
    private Instant deliveredAt;
    private Instant invalidatedAt;
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getPoolId() { return poolId; }
    public void setPoolId(Long poolId) { this.poolId = poolId; }
    public String getBatchNo() { return batchNo; }
    public void setBatchNo(String batchNo) { this.batchNo = batchNo; }
    public byte[] getCodeCiphertext() { return codeCiphertext; }
    public void setCodeCiphertext(byte[] codeCiphertext) { this.codeCiphertext = codeCiphertext; }
    public Integer getKeyVersion() { return keyVersion; }
    public void setKeyVersion(Integer keyVersion) { this.keyVersion = keyVersion; }
    public String getCodeHash() { return codeHash; }
    public void setCodeHash(String codeHash) { this.codeHash = codeHash; }
    public String getActiveCodeHash() { return activeCodeHash; }
    public void setActiveCodeHash(String activeCodeHash) { this.activeCodeHash = activeCodeHash; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public Long getReservedOrderId() { return reservedOrderId; }
    public void setReservedOrderId(Long reservedOrderId) { this.reservedOrderId = reservedOrderId; }
    public Instant getReservedUntil() { return reservedUntil; }
    public void setReservedUntil(Instant reservedUntil) { this.reservedUntil = reservedUntil; }
    public Instant getDeliveredAt() { return deliveredAt; }
    public void setDeliveredAt(Instant deliveredAt) { this.deliveredAt = deliveredAt; }
    public Instant getInvalidatedAt() { return invalidatedAt; }
    public void setInvalidatedAt(Instant invalidatedAt) { this.invalidatedAt = invalidatedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}

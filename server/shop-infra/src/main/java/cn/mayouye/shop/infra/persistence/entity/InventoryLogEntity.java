package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("inventory_log")
public class InventoryLogEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long poolId;
    private Long voucherCodeId;
    private String action;
    private Long orderId;
    private String batchNo;
    private Long operatorId;
    private String reason;
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getPoolId() { return poolId; }
    public void setPoolId(Long poolId) { this.poolId = poolId; }
    public Long getVoucherCodeId() { return voucherCodeId; }
    public void setVoucherCodeId(Long voucherCodeId) { this.voucherCodeId = voucherCodeId; }
    public String getAction() { return action; }
    public void setAction(String action) { this.action = action; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getBatchNo() { return batchNo; }
    public void setBatchNo(String batchNo) { this.batchNo = batchNo; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}

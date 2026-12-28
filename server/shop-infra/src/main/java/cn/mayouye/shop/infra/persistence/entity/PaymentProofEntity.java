package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("payment_proof")
public class PaymentProofEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private Long paymentRecordId;
    private String payerTradeNo;
    private Instant paidTimeClaimed;
    private String proofFileKey;
    private String remark;
    private String reviewStatus;
    private Long reviewedBy;
    private Instant reviewedAt;
    private String rejectReason;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public Long getPaymentRecordId() { return paymentRecordId; }
    public void setPaymentRecordId(Long paymentRecordId) { this.paymentRecordId = paymentRecordId; }
    public String getPayerTradeNo() { return payerTradeNo; }
    public void setPayerTradeNo(String payerTradeNo) { this.payerTradeNo = payerTradeNo; }
    public Instant getPaidTimeClaimed() { return paidTimeClaimed; }
    public void setPaidTimeClaimed(Instant paidTimeClaimed) { this.paidTimeClaimed = paidTimeClaimed; }
    public String getProofFileKey() { return proofFileKey; }
    public void setProofFileKey(String proofFileKey) { this.proofFileKey = proofFileKey; }
    public String getRemark() { return remark; }
    public void setRemark(String remark) { this.remark = remark; }
    public String getReviewStatus() { return reviewStatus; }
    public void setReviewStatus(String reviewStatus) { this.reviewStatus = reviewStatus; }
    public Long getReviewedBy() { return reviewedBy; }
    public void setReviewedBy(Long reviewedBy) { this.reviewedBy = reviewedBy; }
    public Instant getReviewedAt() { return reviewedAt; }
    public void setReviewedAt(Instant reviewedAt) { this.reviewedAt = reviewedAt; }
    public String getRejectReason() { return rejectReason; }
    public void setRejectReason(String rejectReason) { this.rejectReason = rejectReason; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

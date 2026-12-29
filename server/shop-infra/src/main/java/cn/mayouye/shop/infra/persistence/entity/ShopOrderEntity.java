package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.Instant;

@TableName("shop_order")
public class ShopOrderEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String orderNo;
    private String idempotencyKey;
    private Long userId;
    private String email;
    private String clientIp;
    private Long specId;
    private Long fulfillmentMethodId;
    private String fulfillmentType;
    private Long paymentMethodId;
    private String productNameSnapshot;
    private String specNameSnapshot;
    private String fulfillmentNameSnapshot;
    private String redeemUrlSnapshot;
    private String redeemBtnTextSnapshot;
    private String redeemGuideSnapshot;
    private String demoVideoUrlSnapshot;
    private BigDecimal unitPrice;
    private Integer quantity;
    private BigDecimal totalAmount;
    private String currency;
    private String orderStatus;
    private String paymentStatus;
    private String fulfillmentStatus;
    private Integer needsAttention;
    private String attentionReason;
    private Instant proofSubmittedAt;
    private Instant voucherViewedAt;
    private Instant deliveryEmailSentAt;
    private Instant paidAt;
    private Instant completedAt;
    private Instant expiredAt;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getOrderNo() { return orderNo; }
    public void setOrderNo(String orderNo) { this.orderNo = orderNo; }
    public String getIdempotencyKey() { return idempotencyKey; }
    public void setIdempotencyKey(String idempotencyKey) { this.idempotencyKey = idempotencyKey; }
    public Long getUserId() { return userId; }
    public void setUserId(Long userId) { this.userId = userId; }
    public String getEmail() { return email; }
    public void setEmail(String email) { this.email = email; }
    public String getClientIp() { return clientIp; }
    public void setClientIp(String clientIp) { this.clientIp = clientIp; }
    public Long getSpecId() { return specId; }
    public void setSpecId(Long specId) { this.specId = specId; }
    public Long getFulfillmentMethodId() { return fulfillmentMethodId; }
    public void setFulfillmentMethodId(Long fulfillmentMethodId) { this.fulfillmentMethodId = fulfillmentMethodId; }
    public String getFulfillmentType() { return fulfillmentType; }
    public void setFulfillmentType(String fulfillmentType) { this.fulfillmentType = fulfillmentType; }
    public Long getPaymentMethodId() { return paymentMethodId; }
    public void setPaymentMethodId(Long paymentMethodId) { this.paymentMethodId = paymentMethodId; }
    public String getProductNameSnapshot() { return productNameSnapshot; }
    public void setProductNameSnapshot(String productNameSnapshot) { this.productNameSnapshot = productNameSnapshot; }
    public String getSpecNameSnapshot() { return specNameSnapshot; }
    public void setSpecNameSnapshot(String specNameSnapshot) { this.specNameSnapshot = specNameSnapshot; }
    public String getFulfillmentNameSnapshot() { return fulfillmentNameSnapshot; }
    public void setFulfillmentNameSnapshot(String fulfillmentNameSnapshot) { this.fulfillmentNameSnapshot = fulfillmentNameSnapshot; }
    public String getRedeemUrlSnapshot() { return redeemUrlSnapshot; }
    public void setRedeemUrlSnapshot(String redeemUrlSnapshot) { this.redeemUrlSnapshot = redeemUrlSnapshot; }
    public String getRedeemBtnTextSnapshot() { return redeemBtnTextSnapshot; }
    public void setRedeemBtnTextSnapshot(String redeemBtnTextSnapshot) { this.redeemBtnTextSnapshot = redeemBtnTextSnapshot; }
    public String getRedeemGuideSnapshot() { return redeemGuideSnapshot; }
    public void setRedeemGuideSnapshot(String redeemGuideSnapshot) { this.redeemGuideSnapshot = redeemGuideSnapshot; }
    public String getDemoVideoUrlSnapshot() { return demoVideoUrlSnapshot; }
    public void setDemoVideoUrlSnapshot(String demoVideoUrlSnapshot) { this.demoVideoUrlSnapshot = demoVideoUrlSnapshot; }
    public BigDecimal getUnitPrice() { return unitPrice; }
    public void setUnitPrice(BigDecimal unitPrice) { this.unitPrice = unitPrice; }
    public Integer getQuantity() { return quantity; }
    public void setQuantity(Integer quantity) { this.quantity = quantity; }
    public BigDecimal getTotalAmount() { return totalAmount; }
    public void setTotalAmount(BigDecimal totalAmount) { this.totalAmount = totalAmount; }
    public String getCurrency() { return currency; }
    public void setCurrency(String currency) { this.currency = currency; }
    public String getOrderStatus() { return orderStatus; }
    public void setOrderStatus(String orderStatus) { this.orderStatus = orderStatus; }
    public String getPaymentStatus() { return paymentStatus; }
    public void setPaymentStatus(String paymentStatus) { this.paymentStatus = paymentStatus; }
    public String getFulfillmentStatus() { return fulfillmentStatus; }
    public void setFulfillmentStatus(String fulfillmentStatus) { this.fulfillmentStatus = fulfillmentStatus; }
    public Integer getNeedsAttention() { return needsAttention; }
    public void setNeedsAttention(Integer needsAttention) { this.needsAttention = needsAttention; }
    public String getAttentionReason() { return attentionReason; }
    public void setAttentionReason(String attentionReason) { this.attentionReason = attentionReason; }
    public Instant getProofSubmittedAt() { return proofSubmittedAt; }
    public void setProofSubmittedAt(Instant proofSubmittedAt) { this.proofSubmittedAt = proofSubmittedAt; }
    public Instant getVoucherViewedAt() { return voucherViewedAt; }
    public void setVoucherViewedAt(Instant voucherViewedAt) { this.voucherViewedAt = voucherViewedAt; }
    public Instant getDeliveryEmailSentAt() { return deliveryEmailSentAt; }
    public void setDeliveryEmailSentAt(Instant deliveryEmailSentAt) { this.deliveryEmailSentAt = deliveryEmailSentAt; }
    public Instant getPaidAt() { return paidAt; }
    public void setPaidAt(Instant paidAt) { this.paidAt = paidAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
    public Instant getExpiredAt() { return expiredAt; }
    public void setExpiredAt(Instant expiredAt) { this.expiredAt = expiredAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

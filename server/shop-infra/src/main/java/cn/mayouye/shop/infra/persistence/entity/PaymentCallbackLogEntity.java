package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.Instant;

@TableName("payment_callback_log")
public class PaymentCallbackLogEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String channelType;
    private String providerCode;
    private String paymentNo;
    private String channelTradeNo;
    private BigDecimal callbackAmount;
    private Integer signatureValid;
    private Integer amountValid;
    private String processResult;
    private String failureReason;
    private String payloadRedacted;
    private String traceId;
    private Instant receivedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getChannelType() { return channelType; }
    public void setChannelType(String channelType) { this.channelType = channelType; }
    public String getProviderCode() { return providerCode; }
    public void setProviderCode(String providerCode) { this.providerCode = providerCode; }
    public String getPaymentNo() { return paymentNo; }
    public void setPaymentNo(String paymentNo) { this.paymentNo = paymentNo; }
    public String getChannelTradeNo() { return channelTradeNo; }
    public void setChannelTradeNo(String channelTradeNo) { this.channelTradeNo = channelTradeNo; }
    public BigDecimal getCallbackAmount() { return callbackAmount; }
    public void setCallbackAmount(BigDecimal callbackAmount) { this.callbackAmount = callbackAmount; }
    public Integer getSignatureValid() { return signatureValid; }
    public void setSignatureValid(Integer signatureValid) { this.signatureValid = signatureValid; }
    public Integer getAmountValid() { return amountValid; }
    public void setAmountValid(Integer amountValid) { this.amountValid = amountValid; }
    public String getProcessResult() { return processResult; }
    public void setProcessResult(String processResult) { this.processResult = processResult; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public String getPayloadRedacted() { return payloadRedacted; }
    public void setPayloadRedacted(String payloadRedacted) { this.payloadRedacted = payloadRedacted; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
    public Instant getReceivedAt() { return receivedAt; }
    public void setReceivedAt(Instant receivedAt) { this.receivedAt = receivedAt; }
}

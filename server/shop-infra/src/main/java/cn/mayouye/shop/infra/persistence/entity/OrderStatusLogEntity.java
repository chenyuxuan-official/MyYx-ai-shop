package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("order_status_log")
public class OrderStatusLogEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private String fromOrderStatus;
    private String toOrderStatus;
    private String fromPaymentStatus;
    private String toPaymentStatus;
    private String fromFulfillmentStatus;
    private String toFulfillmentStatus;
    private String source;
    private Long operatorId;
    private String reason;
    private String traceId;
    private Instant createdAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getFromOrderStatus() { return fromOrderStatus; }
    public void setFromOrderStatus(String fromOrderStatus) { this.fromOrderStatus = fromOrderStatus; }
    public String getToOrderStatus() { return toOrderStatus; }
    public void setToOrderStatus(String toOrderStatus) { this.toOrderStatus = toOrderStatus; }
    public String getFromPaymentStatus() { return fromPaymentStatus; }
    public void setFromPaymentStatus(String fromPaymentStatus) { this.fromPaymentStatus = fromPaymentStatus; }
    public String getToPaymentStatus() { return toPaymentStatus; }
    public void setToPaymentStatus(String toPaymentStatus) { this.toPaymentStatus = toPaymentStatus; }
    public String getFromFulfillmentStatus() { return fromFulfillmentStatus; }
    public void setFromFulfillmentStatus(String fromFulfillmentStatus) { this.fromFulfillmentStatus = fromFulfillmentStatus; }
    public String getToFulfillmentStatus() { return toFulfillmentStatus; }
    public void setToFulfillmentStatus(String toFulfillmentStatus) { this.toFulfillmentStatus = toFulfillmentStatus; }
    public String getSource() { return source; }
    public void setSource(String source) { this.source = source; }
    public Long getOperatorId() { return operatorId; }
    public void setOperatorId(Long operatorId) { this.operatorId = operatorId; }
    public String getReason() { return reason; }
    public void setReason(String reason) { this.reason = reason; }
    public String getTraceId() { return traceId; }
    public void setTraceId(String traceId) { this.traceId = traceId; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
}

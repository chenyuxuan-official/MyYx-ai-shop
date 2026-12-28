package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("manual_work_order")
public class ManualWorkOrderEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long orderId;
    private String publicFieldsJson;
    private String secretFieldsCiphertext;
    private Integer secretKeyVersion;
    private Instant secretWipedAt;
    private String status;
    private Long assignedAdminId;
    private String resultMessage;
    private String failureReason;
    private String internalNote;
    private Instant startedAt;
    private Instant completedAt;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getOrderId() { return orderId; }
    public void setOrderId(Long orderId) { this.orderId = orderId; }
    public String getPublicFieldsJson() { return publicFieldsJson; }
    public void setPublicFieldsJson(String publicFieldsJson) { this.publicFieldsJson = publicFieldsJson; }
    public String getSecretFieldsCiphertext() { return secretFieldsCiphertext; }
    public void setSecretFieldsCiphertext(String secretFieldsCiphertext) { this.secretFieldsCiphertext = secretFieldsCiphertext; }
    public Integer getSecretKeyVersion() { return secretKeyVersion; }
    public void setSecretKeyVersion(Integer secretKeyVersion) { this.secretKeyVersion = secretKeyVersion; }
    public Instant getSecretWipedAt() { return secretWipedAt; }
    public void setSecretWipedAt(Instant secretWipedAt) { this.secretWipedAt = secretWipedAt; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Long getAssignedAdminId() { return assignedAdminId; }
    public void setAssignedAdminId(Long assignedAdminId) { this.assignedAdminId = assignedAdminId; }
    public String getResultMessage() { return resultMessage; }
    public void setResultMessage(String resultMessage) { this.resultMessage = resultMessage; }
    public String getFailureReason() { return failureReason; }
    public void setFailureReason(String failureReason) { this.failureReason = failureReason; }
    public String getInternalNote() { return internalNote; }
    public void setInternalNote(String internalNote) { this.internalNote = internalNote; }
    public Instant getStartedAt() { return startedAt; }
    public void setStartedAt(Instant startedAt) { this.startedAt = startedAt; }
    public Instant getCompletedAt() { return completedAt; }
    public void setCompletedAt(Instant completedAt) { this.completedAt = completedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

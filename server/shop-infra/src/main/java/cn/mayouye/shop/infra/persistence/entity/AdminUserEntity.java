package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("admin_user")
public class AdminUserEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String username;
    private String passwordHash;
    private String totpSecretCiphertext;
    private Integer totpKeyVersion;
    private Integer totpEnabled;
    private Instant totpBoundAt;
    private Long totpLastUsedStep;
    private String status;
    private Instant lastLoginAt;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getUsername() { return username; }
    public void setUsername(String username) { this.username = username; }
    public String getPasswordHash() { return passwordHash; }
    public void setPasswordHash(String passwordHash) { this.passwordHash = passwordHash; }
    public String getTotpSecretCiphertext() { return totpSecretCiphertext; }
    public void setTotpSecretCiphertext(String totpSecretCiphertext) { this.totpSecretCiphertext = totpSecretCiphertext; }
    public Integer getTotpKeyVersion() { return totpKeyVersion; }
    public void setTotpKeyVersion(Integer totpKeyVersion) { this.totpKeyVersion = totpKeyVersion; }
    public Integer getTotpEnabled() { return totpEnabled; }
    public void setTotpEnabled(Integer totpEnabled) { this.totpEnabled = totpEnabled; }
    public Instant getTotpBoundAt() { return totpBoundAt; }
    public void setTotpBoundAt(Instant totpBoundAt) { this.totpBoundAt = totpBoundAt; }
    public Long getTotpLastUsedStep() { return totpLastUsedStep; }
    public void setTotpLastUsedStep(Long totpLastUsedStep) { this.totpLastUsedStep = totpLastUsedStep; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getLastLoginAt() { return lastLoginAt; }
    public void setLastLoginAt(Instant lastLoginAt) { this.lastLoginAt = lastLoginAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

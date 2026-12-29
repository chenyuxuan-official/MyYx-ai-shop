package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("admin_session")
public class AdminSessionEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String sessionTokenHash;
    private Long adminId;
    private Integer totpVerified;
    private String ip;
    private String userAgentSummary;
    private Instant expiresAt;
    private Instant revokedAt;
    private Instant createdAt;
    private Instant lastSeenAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getSessionTokenHash() { return sessionTokenHash; }
    public void setSessionTokenHash(String sessionTokenHash) { this.sessionTokenHash = sessionTokenHash; }
    public Long getAdminId() { return adminId; }
    public void setAdminId(Long adminId) { this.adminId = adminId; }
    public Integer getTotpVerified() { return totpVerified; }
    public void setTotpVerified(Integer totpVerified) { this.totpVerified = totpVerified; }
    public String getIp() { return ip; }
    public void setIp(String ip) { this.ip = ip; }
    public String getUserAgentSummary() { return userAgentSummary; }
    public void setUserAgentSummary(String userAgentSummary) { this.userAgentSummary = userAgentSummary; }
    public Instant getExpiresAt() { return expiresAt; }
    public void setExpiresAt(Instant expiresAt) { this.expiresAt = expiresAt; }
    public Instant getRevokedAt() { return revokedAt; }
    public void setRevokedAt(Instant revokedAt) { this.revokedAt = revokedAt; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getLastSeenAt() { return lastSeenAt; }
    public void setLastSeenAt(Instant lastSeenAt) { this.lastSeenAt = lastSeenAt; }
}

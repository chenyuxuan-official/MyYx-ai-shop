package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.time.Instant;

@TableName("payment_method")
public class PaymentMethodEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String channelType;
    private String providerCode;
    private String subChannel;
    private String description;
    private String configCiphertext;
    private Integer keyVersion;
    private Integer isActive;
    private Integer sortOrder;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getChannelType() { return channelType; }
    public void setChannelType(String channelType) { this.channelType = channelType; }
    public String getProviderCode() { return providerCode; }
    public void setProviderCode(String providerCode) { this.providerCode = providerCode; }
    public String getSubChannel() { return subChannel; }
    public void setSubChannel(String subChannel) { this.subChannel = subChannel; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getConfigCiphertext() { return configCiphertext; }
    public void setConfigCiphertext(String configCiphertext) { this.configCiphertext = configCiphertext; }
    public Integer getKeyVersion() { return keyVersion; }
    public void setKeyVersion(Integer keyVersion) { this.keyVersion = keyVersion; }
    public Integer getIsActive() { return isActive; }
    public void setIsActive(Integer isActive) { this.isActive = isActive; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

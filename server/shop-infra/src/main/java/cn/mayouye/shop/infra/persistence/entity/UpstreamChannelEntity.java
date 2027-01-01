package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.Instant;

@TableName("upstream_channel")
public class UpstreamChannelEntity {
    @TableId(type = IdType.AUTO) private Long id;
    private String name, protocolType, baseUrl, apiKeyCiphertext, apiSecretCiphertext, apiKeyMasked;
    private Integer keyVersion;
    private String redeemMode, externalRedeemUrl, deliveryMode;
    private BigDecimal lowBalanceThreshold, lastBalance;
    private String balanceCurrency, lastPingStatus, lastPingError;
    private Integer lastPingLatencyMs, isActive;
    private Instant lastPingAt, lastSyncedAt, lastLowBalanceAlertAt, createdAt, updatedAt;
    public Long getId(){return id;} public void setId(Long v){id=v;}
    public String getName(){return name;} public void setName(String v){name=v;}
    public String getProtocolType(){return protocolType;} public void setProtocolType(String v){protocolType=v;}
    public String getBaseUrl(){return baseUrl;} public void setBaseUrl(String v){baseUrl=v;}
    public String getApiKeyCiphertext(){return apiKeyCiphertext;} public void setApiKeyCiphertext(String v){apiKeyCiphertext=v;}
    public String getApiSecretCiphertext(){return apiSecretCiphertext;} public void setApiSecretCiphertext(String v){apiSecretCiphertext=v;}
    public Integer getKeyVersion(){return keyVersion;} public void setKeyVersion(Integer v){keyVersion=v;}
    public String getApiKeyMasked(){return apiKeyMasked;} public void setApiKeyMasked(String v){apiKeyMasked=v;}
    public String getRedeemMode(){return redeemMode;} public void setRedeemMode(String v){redeemMode=v;}
    public String getExternalRedeemUrl(){return externalRedeemUrl;} public void setExternalRedeemUrl(String v){externalRedeemUrl=v;}
    public String getDeliveryMode(){return deliveryMode;} public void setDeliveryMode(String v){deliveryMode=v;}
    public BigDecimal getLowBalanceThreshold(){return lowBalanceThreshold;} public void setLowBalanceThreshold(BigDecimal v){lowBalanceThreshold=v;}
    public BigDecimal getLastBalance(){return lastBalance;} public void setLastBalance(BigDecimal v){lastBalance=v;}
    public String getBalanceCurrency(){return balanceCurrency;} public void setBalanceCurrency(String v){balanceCurrency=v;}
    public String getLastPingStatus(){return lastPingStatus;} public void setLastPingStatus(String v){lastPingStatus=v;}
    public Integer getLastPingLatencyMs(){return lastPingLatencyMs;} public void setLastPingLatencyMs(Integer v){lastPingLatencyMs=v;}
    public String getLastPingError(){return lastPingError;} public void setLastPingError(String v){lastPingError=v;}
    public Integer getIsActive(){return isActive;} public void setIsActive(Integer v){isActive=v;}
    public Instant getLastPingAt(){return lastPingAt;} public void setLastPingAt(Instant v){lastPingAt=v;}
    public Instant getLastSyncedAt(){return lastSyncedAt;} public void setLastSyncedAt(Instant v){lastSyncedAt=v;}
    public Instant getLastLowBalanceAlertAt(){return lastLowBalanceAlertAt;} public void setLastLowBalanceAlertAt(Instant v){lastLowBalanceAlertAt=v;}
    public Instant getCreatedAt(){return createdAt;} public void setCreatedAt(Instant v){createdAt=v;}
    public Instant getUpdatedAt(){return updatedAt;} public void setUpdatedAt(Instant v){updatedAt=v;}
}

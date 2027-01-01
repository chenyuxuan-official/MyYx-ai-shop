package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;

@TableName("spec_fulfillment_method")
public class SpecFulfillmentMethodEntity {
    private Long specId;
    private Long methodId;
    private BigDecimal priceDeltaOverride;
    private String manualStockMode;
    private Integer manualStockQty;
    private Integer isActive;
    private Integer sortOrder;

    public Long getSpecId() { return specId; }
    public void setSpecId(Long specId) { this.specId = specId; }
    public Long getMethodId() { return methodId; }
    public void setMethodId(Long methodId) { this.methodId = methodId; }
    public BigDecimal getPriceDeltaOverride() { return priceDeltaOverride; }
    public void setPriceDeltaOverride(BigDecimal priceDeltaOverride) { this.priceDeltaOverride = priceDeltaOverride; }
    public String getManualStockMode() { return manualStockMode; }
    public void setManualStockMode(String manualStockMode) { this.manualStockMode = manualStockMode; }
    public Integer getManualStockQty() { return manualStockQty; }
    public void setManualStockQty(Integer manualStockQty) { this.manualStockQty = manualStockQty; }
    public Integer getIsActive() { return isActive; }
    public void setIsActive(Integer isActive) { this.isActive = isActive; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }

    private String descriptionOverride;
    public String getDescriptionOverride() { return descriptionOverride; }
    public void setDescriptionOverride(String value) { this.descriptionOverride = value; }

    private String fieldsOverride;
    public String getFieldsOverride() { return fieldsOverride; }
    public void setFieldsOverride(String value) { this.fieldsOverride = value; }

    private Integer dailyLimit;
    public Integer getDailyLimit() { return dailyLimit; }
    public void setDailyLimit(Integer value) { this.dailyLimit = value; }

    private Integer totalLimit;
    public Integer getTotalLimit() { return totalLimit; }
    public void setTotalLimit(Integer value) { this.totalLimit = value; }

    private Integer allowBackorder;
    public Integer getAllowBackorder() { return allowBackorder; }
    public void setAllowBackorder(Integer value) { this.allowBackorder = value; }

    private Long upstreamChannelId;
    private String upstreamSkuId;
    private String upstreamProductId;
    private BigDecimal maxCostPrice;
    public Long getUpstreamChannelId() { return upstreamChannelId; }
    public void setUpstreamChannelId(Long value) { this.upstreamChannelId = value; }
    public String getUpstreamSkuId() { return upstreamSkuId; }
    public void setUpstreamSkuId(String value) { this.upstreamSkuId = value; }
    public String getUpstreamProductId() { return upstreamProductId; }
    public void setUpstreamProductId(String value) { this.upstreamProductId = value; }
    public BigDecimal getMaxCostPrice() { return maxCostPrice; }
    public void setMaxCostPrice(BigDecimal value) { this.maxCostPrice = value; }

    public String fieldsFor(FulfillmentMethodEntity method) {
        return fieldsOverride == null ? method.getRequiredFieldsJson() : fieldsOverride;
    }

    public String descriptionFor(FulfillmentMethodEntity method) {
        return descriptionOverride == null ? method.getDescription() : descriptionOverride;
    }
}

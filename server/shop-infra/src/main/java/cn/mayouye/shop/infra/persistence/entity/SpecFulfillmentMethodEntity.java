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
}

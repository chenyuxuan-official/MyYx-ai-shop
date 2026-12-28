package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.TableName;

@TableName("spec_payment_method")
public class SpecPaymentMethodEntity {
    private Long specId;
    private Long paymentMethodId;
    private Integer isActive;
    private Integer sortOrder;

    public Long getSpecId() { return specId; }
    public void setSpecId(Long specId) { this.specId = specId; }
    public Long getPaymentMethodId() { return paymentMethodId; }
    public void setPaymentMethodId(Long paymentMethodId) { this.paymentMethodId = paymentMethodId; }
    public Integer getIsActive() { return isActive; }
    public void setIsActive(Integer isActive) { this.isActive = isActive; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
}

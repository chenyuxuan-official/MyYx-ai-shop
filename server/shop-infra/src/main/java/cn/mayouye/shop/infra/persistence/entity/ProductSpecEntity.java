package cn.mayouye.shop.infra.persistence.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import java.math.BigDecimal;
import java.time.Instant;

@TableName("product_spec")
public class ProductSpecEntity {
    @TableId(type = IdType.AUTO)
    private Long id;
    private Long brandId;
    private String name;
    private String description;
    private String intro;
    private BigDecimal price;
    private BigDecimal costPrice;
    private String upstreamCode;
    private String mustRead;
    private Integer mustReadAck;
    private String redeemUrl;
    private String redeemBtnText;
    private String redeemGuide;
    private String demoVideoUrl;
    private String status;
    private Instant archivedAt;
    private Integer sortOrder;
    private Instant createdAt;
    private Instant updatedAt;

    public Long getId() { return id; }
    public void setId(Long id) { this.id = id; }
    public Long getBrandId() { return brandId; }
    public void setBrandId(Long brandId) { this.brandId = brandId; }
    public String getName() { return name; }
    public void setName(String name) { this.name = name; }
    public String getDescription() { return description; }
    public void setDescription(String description) { this.description = description; }
    public String getIntro() { return intro; }
    public void setIntro(String intro) { this.intro = intro; }
    public BigDecimal getPrice() { return price; }
    public void setPrice(BigDecimal price) { this.price = price; }
    public BigDecimal getCostPrice() { return costPrice; }
    public void setCostPrice(BigDecimal costPrice) { this.costPrice = costPrice; }
    public String getUpstreamCode() { return upstreamCode; }
    public void setUpstreamCode(String upstreamCode) { this.upstreamCode = upstreamCode; }
    public String getMustRead() { return mustRead; }
    public void setMustRead(String mustRead) { this.mustRead = mustRead; }
    public Integer getMustReadAck() { return mustReadAck; }
    public void setMustReadAck(Integer mustReadAck) { this.mustReadAck = mustReadAck; }
    public String getRedeemUrl() { return redeemUrl; }
    public void setRedeemUrl(String redeemUrl) { this.redeemUrl = redeemUrl; }
    public String getRedeemBtnText() { return redeemBtnText; }
    public void setRedeemBtnText(String redeemBtnText) { this.redeemBtnText = redeemBtnText; }
    public String getRedeemGuide() { return redeemGuide; }
    public void setRedeemGuide(String redeemGuide) { this.redeemGuide = redeemGuide; }
    public String getDemoVideoUrl() { return demoVideoUrl; }
    public void setDemoVideoUrl(String demoVideoUrl) { this.demoVideoUrl = demoVideoUrl; }
    public String getStatus() { return status; }
    public void setStatus(String status) { this.status = status; }
    public Instant getArchivedAt() { return archivedAt; }
    public void setArchivedAt(Instant archivedAt) { this.archivedAt = archivedAt; }
    public Integer getSortOrder() { return sortOrder; }
    public void setSortOrder(Integer sortOrder) { this.sortOrder = sortOrder; }
    public Instant getCreatedAt() { return createdAt; }
    public void setCreatedAt(Instant createdAt) { this.createdAt = createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public void setUpdatedAt(Instant updatedAt) { this.updatedAt = updatedAt; }
}

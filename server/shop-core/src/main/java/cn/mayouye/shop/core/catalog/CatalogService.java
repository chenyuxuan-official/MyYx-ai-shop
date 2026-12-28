package cn.mayouye.shop.core.catalog;

import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class CatalogService {

    public List<CategoryVO> listActiveCategories() {
        return List.of(new CategoryVO("1", "AI 会员代充", "", 10, "ACTIVE"));
    }

    public List<ProductBrandVO> listOnSaleProducts(String categoryId, Boolean featured) {
        ProductBrandVO chatGpt = new ProductBrandVO(
                "100",
                "1",
                "ChatGPT · OpenAI",
                "独享 Plus / Team 卡密秒发，支持邮箱自动备份",
                "首期主打 ChatGPT 会员规格，后续平滑扩展 Gemini 与 Claude。",
                "",
                "",
                true,
                "89.00",
                "CNY",
                List.of(
                        new ProductBrandVO.ProductSpecSummaryVO(
                                "1001",
                                "ChatGPT Plus 独享月卡",
                                "自动发卡密 + 合作兑换页图文指引",
                                "89.00",
                                "IN_STOCK",
                                "ON_SALE")));
        return List.of(chatGpt).stream()
                .filter(b -> categoryId == null || categoryId.isBlank() || categoryId.equals(b.categoryId()))
                .filter(b -> featured == null || featured.equals(b.featured()))
                .toList();
    }
}

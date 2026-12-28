package cn.mayouye.shop.core.site;

import cn.mayouye.shop.infra.persistence.entity.SiteSettingEntity;
import cn.mayouye.shop.infra.persistence.mapper.SiteSettingMapper;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Service;

/**
 * 站点轻量公开配置服务（读取真实 MySQL site_setting 表）。
 */
@Service
public class SiteConfigService {

    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();

    private final SiteSettingMapper siteSettingMapper;

    public SiteConfigService(SiteSettingMapper siteSettingMapper) {
        this.siteSettingMapper = siteSettingMapper;
    }

    public SiteConfigVO getPublicSiteConfig() {
        List<SiteSettingEntity> rows = siteSettingMapper.selectList(null);
        Map<String, String> map = new HashMap<>();
        for (SiteSettingEntity row : rows) {
            map.put(row.getSettingKey(), row.getSettingValue());
        }

        String siteName = map.getOrDefault("site_name", "麻油夜宵AI小铺");
        String announcement = map.getOrDefault("announcement", "深夜自助秒发卡密，支付后自动发送至收货邮箱");
        SiteConfigVO.SupportContactVO contact = new SiteConfigVO.SupportContactVO(
                map.getOrDefault("support_tg", ""),
                map.getOrDefault("support_wechat", ""),
                map.getOrDefault("support_email", ""),
                map.getOrDefault("support_hours", "10:00 - 02:00 (UTC+8)"));
        List<String> upcoming = parseUpcomingBrands(map.get("upcoming_brands_json"));
        return new SiteConfigVO(siteName, announcement, contact, upcoming);
    }

    private List<String> parseUpcomingBrands(String json) {
        if (json == null || json.isBlank()) {
            return List.of("Gemini", "Claude");
        }
        try {
            return OBJECT_MAPPER.readValue(json, new TypeReference<>() {});
        } catch (Exception ex) {
            return List.of("Gemini", "Claude");
        }
    }
}

package cn.mayouye.shop.core.site;

import java.util.List;
import org.springframework.stereotype.Service;

@Service
public class SiteConfigService {

    public SiteConfigVO getPublicSiteConfig() {
        return new SiteConfigVO(
                "麻油夜宵AI小铺",
                "深夜自助秒发卡密，支付后自动发送至收货邮箱",
                new SiteConfigVO.SupportContactVO("", "", "", "10:00 - 02:00 (UTC+8)"),
                List.of("Gemini", "Claude"));
    }
}

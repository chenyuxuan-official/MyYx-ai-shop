package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.*;
import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

import cn.mayouye.shop.core.payment.PaymentCallbackService;
import cn.mayouye.shop.paymentgateway.ZPayConfig;
import cn.mayouye.shop.paymentgateway.ZPayGatewayAdapter;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@SpringBootTest
@AutoConfigureMockMvc
class ShopGoldenPathContractTest {

    @Autowired
    private MockMvc mockMvc;

    @Autowired
    private PaymentCallbackService paymentCallbackService;

    @Autowired
    private ZPayConfig zPayConfig;

    @Test
    void siteConfigAndCatalogConformToApiV03Contract() throws Exception {
        mockMvc.perform(get("/api/shop/site-config"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.message").value("操作成功"))
                .andExpect(jsonPath("$.traceId", not(emptyOrNullString())))
                .andExpect(jsonPath("$.timestamp", matchesRegex("^\\d{4}-\\d{2}-\\d{2}T.*Z$")))
                .andExpect(jsonPath("$.data.siteName").value("麻油夜宵AI小铺"))
                .andExpect(jsonPath("$.data.upcomingBrands", contains("Gemini", "Claude")));

        mockMvc.perform(get("/api/shop/categories"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].id").isString())
                .andExpect(jsonPath("$.data[0].status").value("ACTIVE"));

        mockMvc.perform(get("/api/shop/products"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data[0].id").isString())
                .andExpect(jsonPath("$.data[0].minPrice").value("89.00"))
                .andExpect(jsonPath("$.data[0].specs[0].stockStatus").value("IN_STOCK"));

        mockMvc.perform(get("/api/admin/health"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(0))
                .andExpect(jsonPath("$.data.status").value("UP"))
                .andExpect(jsonPath("$.data.outboxBacklog").value(0));
    }

    @Test
    void zpayCallbackVerifiesSignatureAndReturnRedirectsByOrderNo() throws Exception {
        String paymentNo = ZPayGatewayAdapter.generatePaymentNo();
        String orderNo = "ORD20261228K9X2M7Q4P1";
        paymentCallbackService.registerPendingPayment(paymentNo, orderNo, new BigDecimal("89.00"));

        // 1. 篡改/非法签名必须被拒
        mockMvc.perform(get("/api/callbacks/zpay")
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", paymentNo)
                        .param("trade_no", "ZP0001")
                        .param("money", "89.00")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("sign_type", "MD5")
                        .param("sign", "00000000000000000000000000000000"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("fail"));

        // 2. 合法签名返回纯文本 success
        Map<String, String> validParams = new LinkedHashMap<>();
        validParams.put("pid", zPayConfig.pid());
        validParams.put("out_trade_no", paymentNo);
        validParams.put("trade_no", "ZP0001");
        validParams.put("money", "89.00");
        validParams.put("trade_status", "TRADE_SUCCESS");
        validParams.put("type", "alipay");
        String sign = ZPayGatewayAdapter.sign(validParams, zPayConfig.key());

        mockMvc.perform(get("/api/callbacks/zpay")
                        .param("pid", zPayConfig.pid())
                        .param("out_trade_no", paymentNo)
                        .param("trade_no", "ZP0001")
                        .param("money", "89.00")
                        .param("trade_status", "TRADE_SUCCESS")
                        .param("type", "alipay")
                        .param("sign_type", "MD5")
                        .param("sign", sign))
                .andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.TEXT_PLAIN))
                .andExpect(content().string("success"));

        // 3. GET /return 按 out_trade_no 反查 orderNo 并 303 重定向
        mockMvc.perform(get("/api/callbacks/zpay/return").param("out_trade_no", paymentNo))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return?orderNo=" + orderNo));

        // 4. 未知单号安全回退 /pay/return，不透传 paymentNo
        mockMvc.perform(get("/api/callbacks/zpay/return").param("out_trade_no", "999999999999999999999999"))
                .andExpect(status().isSeeOther())
                .andExpect(header().string("Location", "/pay/return"));
    }

    @Test
    void exportsRealSpringDocOpenApiContract() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.openapi", startsWith("3.")))
                .andExpect(jsonPath("$.paths['/api/shop/site-config'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/categories'].get").exists())
                .andExpect(jsonPath("$.paths['/api/shop/products'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/health'].get").exists())
                .andExpect(jsonPath("$.paths['/api/callbacks/zpay'].get").exists())
                .andExpect(jsonPath("$.paths['/api/callbacks/zpay/return'].get").exists())
                .andReturn();

        String rawJson = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        ObjectMapper prettyMapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
        JsonNode tree = prettyMapper.readTree(rawJson);
        String formatted = prettyMapper.writeValueAsString(tree) + "\n";

        Path target = Path.of("..", "..", "packages", "api-types", "openapi.json").normalize();
        if (Boolean.parseBoolean(System.getProperty("shop.openapi.export", "false"))) {
            Files.createDirectories(target.getParent());
            Files.writeString(target, formatted, StandardCharsets.UTF_8);
        }
        assertTrue(tree.path("components").path("schemas").size() > 0, "OpenAPI schemas must be generated");
    }
}

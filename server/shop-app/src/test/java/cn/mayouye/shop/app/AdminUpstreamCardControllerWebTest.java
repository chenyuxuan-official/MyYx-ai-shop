package cn.mayouye.shop.app;

import static org.hamcrest.Matchers.containsString;
import static org.hamcrest.Matchers.is;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import cn.mayouye.shop.app.controller.AdminUpstreamCardController;
import cn.mayouye.shop.app.web.AdminAuthInterceptor;
import cn.mayouye.shop.core.admin.AdminAuthService;
import cn.mayouye.shop.core.upstream.UpstreamCardVaultService;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.node.ObjectNode;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springdoc.core.configuration.SpringDocConfiguration;
import org.springdoc.core.properties.SpringDocConfigProperties;
import org.springdoc.webmvc.core.configuration.SpringDocWebMvcConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.autoconfigure.jackson.JacksonAutoConfiguration;
import org.springframework.boot.test.autoconfigure.web.servlet.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

@WebMvcTest(controllers = AdminUpstreamCardController.class)
@Import(AdminAuthInterceptor.class)
@ImportAutoConfiguration({
    SpringDocConfiguration.class,
    SpringDocWebMvcConfiguration.class,
    SpringDocConfigProperties.class,
    JacksonAutoConfiguration.class
})
class AdminUpstreamCardControllerWebTest {

    @Autowired
    private MockMvc mockMvc;

    @MockitoBean
    private UpstreamCardVaultService vaultService;

    @MockitoBean
    private AdminAuthService adminAuthService;

    @BeforeEach
    void setUpAuth() {
        when(adminAuthService.authenticate(any()))
                .thenReturn(new AdminAuthService.AdminPrincipal(1L, "admin", 100L));
    }

    @Test
    void endpointsReturnExpectedHeadersAndPayloads() throws Exception {
        var summary = new UpstreamCardVaultService.UpstreamCardVaultSummaryVO(
                1, "54.50", 1, 0, 1, 1, "54.50", 0, 1, 0, 0, 0.0, 0, "0.00", Instant.now());
        var item = new UpstreamCardVaultService.UpstreamCardRecordVO(
                "1", "101", "ORD-SAFE", "301", "ChatGPT Plus", "PH 半价", "10", "主供货渠道 A",
                "UP-1", "10011", "UPSTREAM_API", "54.50", "CNY", "OC-G****9E1D", "UNDELIVERED_SAFE",
                false, "退款拦截留存·从未显密未发邮", "REFUNDED", "REFUNDED", "PROCESSING",
                "UNUSED_FRESH", "", "", Instant.now(), "SAFE_RECYCLABLE", "", null, null, "", null, Instant.now(), Instant.now());

        when(vaultService.list(any(), any(), any(), any(), any(), any(), any(), anyInt(), anyInt()))
                .thenReturn(new UpstreamCardVaultService.UpstreamCardVaultPageVO(summary, 1, 20, 1, List.of(item)));
        when(vaultService.reveal(eq(1L), anyLong(), anyString()))
                .thenReturn(new UpstreamCardVaultService.UpstreamCardRevealVO("1", "ORD-SAFE", "OC-PLAIN", "OC-G****9E1D", "", false));
        when(vaultService.syncStatus(any(), anyLong(), anyString()))
                .thenReturn(new UpstreamCardVaultService.UpstreamCardSyncStatusResultVO(1, 1, 0, Instant.now(), List.of(item)));
        when(vaultService.recycle(eq(1L), any(), anyLong(), anyString()))
                .thenReturn(new UpstreamCardVaultService.UpstreamCardRecycleResultVO("1", "500", "20", "本地池", Instant.now(), 0, item));
        when(vaultService.export(any(), anyLong(), anyString()))
                .thenReturn("\uFEFF订单号,卡密\r\n\"ORD-SAFE\",\"OC-G****9E1D\"\r\n".getBytes(StandardCharsets.UTF_8));

        mockMvc.perform(get("/api/admin/upstream-cards"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.summary.safeRecyclableCount", is(1)))
                .andExpect(jsonPath("$.data.items[0].recycleEligibility", is("SAFE_RECYCLABLE")));

        mockMvc.perform(post("/api/admin/upstream-cards/1/reveal"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("Cache-Control", containsString("private")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(jsonPath("$.data.code", is("OC-PLAIN")));

        mockMvc.perform(post("/api/admin/upstream-cards/sync-status")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"ids\":[\"1\"]}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.syncedCount", is(1)));

        mockMvc.perform(post("/api/admin/upstream-cards/1/recycle")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"targetPoolId\":\"20\",\"confirmExposedRisk\":false,\"autoFulfillBackorders\":true}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.recycledVoucherId", is("500")));

        mockMvc.perform(post("/api/admin/upstream-cards/export")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"mode\":\"MASKED_RECON\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("Cache-Control", containsString("no-store")))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("Content-Disposition", containsString("upstream-cards.csv")));
    }

    @Test
    void generatesAndMergesSpringDocOpenApiSlice() throws Exception {
        MvcResult result = mockMvc.perform(get("/v3/api-docs"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.paths['/api/admin/upstream-cards'].get").exists())
                .andExpect(jsonPath("$.paths['/api/admin/upstream-cards/{id}/reveal'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/upstream-cards/sync-status'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/upstream-cards/{id}/recycle'].post").exists())
                .andExpect(jsonPath("$.paths['/api/admin/upstream-cards/export'].post").exists())
                .andReturn();

        if (Boolean.parseBoolean(System.getProperty("shop.openapi.merge", "false"))) {
            ObjectMapper mapper = new ObjectMapper().enable(SerializationFeature.INDENT_OUTPUT);
            JsonNode slice = mapper.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
            Path target = Path.of("..", "..", "packages", "api-types", "openapi.json").normalize();
            ObjectNode existing = (ObjectNode) mapper.readTree(Files.readString(target, StandardCharsets.UTF_8));

            ObjectNode paths = (ObjectNode) existing.path("paths");
            Iterator<Map.Entry<String, JsonNode>> pi = slice.path("paths").fields();
            while (pi.hasNext()) {
                var e = pi.next();
                paths.set(e.getKey(), e.getValue());
            }
            ObjectNode schemas = (ObjectNode) existing.path("components").path("schemas");
            Iterator<Map.Entry<String, JsonNode>> si = slice.path("components").path("schemas").fields();
            while (si.hasNext()) {
                var e = si.next();
                schemas.set(e.getKey(), e.getValue());
            }
            Files.writeString(target, mapper.writeValueAsString(existing) + "\n", StandardCharsets.UTF_8);
        }
    }
}

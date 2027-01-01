package cn.mayouye.shop.core.upstream;

import static org.junit.jupiter.api.Assertions.assertEquals;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.lang.reflect.Method;
import org.junit.jupiter.api.Test;

/** 纯协议转换回归测试，不启动 Spring、MySQL 或 Redis。 */
class UpstreamProtocolCompatibilityTest {
    private static final ObjectMapper JSON = new ObjectMapper();

    @Test
    void localizedTextAndCategoryShapesAreSupported() throws Exception {
        var node = JSON.readTree("{\"name\":{\"en-US\":\"English\",\"zh_CN\":\"中文\"}}");
        assertEquals("中文", UpstreamChannelService.extractLocalizedText(node, "name"));
        assertEquals("English", UpstreamChannelService.extractLocalizedText(JSON.readTree("{\"name\":{\"en-US\":\"English\"}}"), "name"));
    }

    @Test
    void cardPayloadNeverUsesProcessingMessageAndTakesFirstLine() throws Exception {
        Method m = UpstreamFulfillmentOutboxHandler.class.getDeclaredMethod("extractCardCode", com.fasterxml.jackson.databind.JsonNode.class);
        m.setAccessible(true);
        assertEquals("CARD-1", m.invoke(null, JSON.readTree("{\"status\":\"processing\",\"message\":\"处理中\",\"payload\":\"\\n CARD-1\\nCARD-2\"}")));
        assertEquals("", m.invoke(null, JSON.readTree("{\"status\":\"processing\",\"message\":\"处理中\"}")));
    }

}

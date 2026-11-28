package io.github.amcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class LocaleAndModelCatalogTest {

    @Test
    void detectsChineseLocalesAndDefaultsAllOthersToEnglish() {
        assertTrue(AmcpLocale.isChinese("zh_cn"));
        assertTrue(AmcpLocale.isChinese("zh_tw"));
        assertTrue(AmcpLocale.isChinese("zh_hk"));
        assertTrue(AmcpLocale.isChinese("zh-CN"));
        assertTrue(AmcpLocale.isChinese("zh"));

        assertFalse(AmcpLocale.isChinese("en_us"));
        assertFalse(AmcpLocale.isChinese("en_gb"));
        assertFalse(AmcpLocale.isChinese("ja_jp"));
        assertFalse(AmcpLocale.isChinese("de_de"));
        assertFalse(AmcpLocale.isChinese(""));
        assertFalse(AmcpLocale.isChinese(null));

        assertEquals("Daydreaming~", AmcpLocale.text(false, "正在发呆中~", "Daydreaming~"));
        assertEquals("正在发呆中~", AmcpLocale.text(true, "正在发呆中~", "Daydreaming~"));
        assertEquals("My brain went missing~",
                AmcpLocale.text(false, "我的脑子丢掉啦~", "My brain went missing~"));
    }

    @Test
    void buildsCandidateEndpointsAndParsesOpenAiAndOllamaPayloads() {
        assertEquals(
                List.of("https://api.example.com/v1/models"),
                ModelCatalogSupport.candidateEndpoints("https://api.example.com/v1/"));
        assertEquals(
                List.of("http://localhost:11434/models", "http://localhost:11434/v1/models"),
                ModelCatalogSupport.candidateEndpoints("http://localhost:11434"));
        assertEquals(
                List.of("https://api.example.com/v1/models"),
                ModelCatalogSupport.candidateEndpoints("https://api.example.com/v1/chat/completions"));
        assertTrue(ModelCatalogSupport.candidateEndpoints("ftp://invalid").isEmpty());

        String openAiJson = """
                {"object":"list","data":[
                  {"id":"gpt-4o-mini"},
                  {"id":"deepseek-chat"},
                  {"id":"gpt-4o-mini"},
                  {"id":"  "}
                ]}""";
        assertEquals(
                List.of("deepseek-chat", "gpt-4o-mini"),
                ModelCatalogSupport.parseModelIds(openAiJson));

        String ollamaJson = """
                {"models":[{"name":"qwen2.5:14b"},{"name":"llama3.1:8b"}]}""";
        assertEquals(
                List.of("llama3.1:8b", "qwen2.5:14b"),
                ModelCatalogSupport.parseModelIds(ollamaJson));

        assertTrue(ModelCatalogSupport.parseModelIds("{not-json").isEmpty());

        List<String> all = List.of("deepseek-chat", "deepseek-reasoner", "gpt-4o-mini");
        assertEquals(all, ModelCatalogSupport.filterModels(all, ""));
        assertEquals(
                List.of("deepseek-chat", "deepseek-reasoner"),
                ModelCatalogSupport.filterModels(all, "DEEP"));
    }

    @Test
    void langFilesHaveMatchingValidTranslationKeys() {
        JsonObject en = loadLang("/assets/amcp/lang/en_us.json");
        JsonObject zhCn = loadLang("/assets/amcp/lang/zh_cn.json");
        JsonObject zhTw = loadLang("/assets/amcp/lang/zh_tw.json");
        JsonObject zhHk = loadLang("/assets/amcp/lang/zh_hk.json");

        Set<String> expected = en.keySet();
        assertTrue(expected.contains("amcp.ui.config.title"));
        assertTrue(expected.contains("amcp.ui.models.count"));
        assertEquals(expected, zhCn.keySet());
        assertEquals(expected, zhTw.keySet());
        assertEquals(expected, zhHk.keySet());
    }

    private static JsonObject loadLang(String resourcePath) {
        var stream = LocaleAndModelCatalogTest.class.getResourceAsStream(resourcePath);
        assertNotNull(stream, "Missing lang resource: " + resourcePath);
        try (var reader = new InputStreamReader(stream, StandardCharsets.UTF_8)) {
            return JsonParser.parseReader(reader).getAsJsonObject();
        } catch (Exception error) {
            throw new AssertionError("Failed reading " + resourcePath, error);
        }
    }
}

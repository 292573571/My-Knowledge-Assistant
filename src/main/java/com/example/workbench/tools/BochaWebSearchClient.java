package com.example.workbench.tools;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

@Component
public class BochaWebSearchClient implements WebSearchClient {

    private static final Logger log = LoggerFactory.getLogger(BochaWebSearchClient.class);

    private final ObjectMapper objectMapper;
    private final String apiKey;
    private final String baseUrl;
    private final int count;
    private final HttpClient httpClient;

    public BochaWebSearchClient(
            ObjectMapper objectMapper,
            @Value("${workbench.rag.web-search.bocha.api-key:}") String apiKey,
            @Value("${workbench.rag.web-search.bocha.base-url:https://api.bochaai.com}") String baseUrl,
            @Value("${workbench.rag.web-search.bocha.count:8}") int count) {
        this.objectMapper = objectMapper;
        this.apiKey = apiKey == null ? "" : apiKey.strip();
        this.baseUrl = baseUrl == null || baseUrl.isBlank() ? "https://api.bochaai.com" : baseUrl.strip();
        this.count = Math.max(1, Math.min(count, 50));
        this.httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofSeconds(10))
                .build();
    }

    @Override
    public String name() {
        return "bocha";
    }

    @Override
    public boolean isConfigured() {
        return !apiKey.isBlank();
    }

    @Override
    public List<WebSearchResult> search(String query, SearchFreshness freshness) {
        if (!isConfigured()) {
            log.debug("Bocha web search skipped: api key not configured");
            return List.of();
        }
        String effectiveQuery = query == null ? "" : query.strip();
        if (effectiveQuery.isBlank()) {
            return List.of();
        }
        SearchFreshness requested = freshness == null ? SearchFreshness.WEEK : freshness;
        try {
            HttpResponse<String> response = post(effectiveQuery, requested);
            // freshness 取值不被接受时（400）退回不限制时间，避免整条搜索链路因参数问题失效。
            if (response.statusCode() == 400 && requested != SearchFreshness.NONE) {
                log.warn("Bocha rejected freshness={}, retrying with noLimit", requested.code());
                response = post(effectiveQuery, SearchFreshness.NONE);
            }
            if (response.statusCode() != 200) {
                log.warn("Bocha web search failed status={} freshness={} body={}",
                        response.statusCode(), requested.code(), truncate(response.body()));
                return List.of();
            }
            List<WebSearchResult> results = parse(response.body());
            log.info("Bocha web search completed freshness={} queryChars={} results={}",
                    requested.code(), effectiveQuery.length(), results.size());
            return results;
        } catch (Exception exception) {
            log.warn("Bocha web search error errorType={} message={}", exception.getClass().getSimpleName(), exception.getMessage());
            return List.of();
        }
    }

    private HttpResponse<String> post(String query, SearchFreshness freshness) throws Exception {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("query", query);
        payload.put("freshness", freshness.code());
        payload.put("summary", true);
        payload.put("count", count);
        HttpRequest request = HttpRequest.newBuilder()
                .uri(URI.create(baseUrl.replaceAll("/+$", "") + "/v1/web-search"))
                .header("Authorization", "Bearer " + apiKey)
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(payload)))
                .timeout(Duration.ofSeconds(15))
                .build();
        return httpClient.send(request, HttpResponse.BodyHandlers.ofString());
    }

    List<WebSearchResult> parse(String json) {
        try {
            JsonNode root = objectMapper.readTree(json);
            // 博查响应结构：{"code":200,"data":{"webPages":{"value":[...]}, ...}}
            // 之前直接 root.path("webPages") 找不到，嵌套在 data 下面，导致 0 results。
            JsonNode value = root.path("data").path("webPages").path("value");
            if (!value.isArray()) {
                log.debug("Bocha web search parse: webPages.value missing or not array, rootKeys={}",
                        collectTopLevelKeys(root));
                return List.of();
            }
            List<WebSearchResult> results = new ArrayList<>();
            for (JsonNode item : value) {
                String title = text(item, "name");
                String url = text(item, "url");
                String snippet = text(item, "summary");
                if (snippet.isBlank()) {
                    snippet = text(item, "snippet");
                }
                if (url.isBlank()) {
                    continue;
                }
                results.add(new WebSearchResult(title, url, snippet));
            }
            return results;
        } catch (Exception exception) {
            log.warn("Bocha web search parse error errorType={}", exception.getClass().getSimpleName());
            return List.of();
        }
    }

    private String text(JsonNode node, String field) {
        JsonNode value = node.get(field);
        return value == null || value.isNull() ? "" : value.asText();
    }

    private String truncate(String value) {
        if (value == null) {
            return "";
        }
        return value.length() > 500 ? value.substring(0, 500) : value;
    }

    private static java.util.Set<String> collectTopLevelKeys(JsonNode node) {
        java.util.Set<String> keys = new java.util.LinkedHashSet<>();
        node.fieldNames().forEachRemaining(keys::add);
        return keys;
    }
}

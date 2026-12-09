package com.example.workbench.tools;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.util.List;
import org.junit.jupiter.api.Test;

class WebSearchServiceTest {

    private static WebSearchClient client(String name, boolean configured) {
        WebSearchClient client = mock(WebSearchClient.class);
        when(client.name()).thenReturn(name);
        when(client.isConfigured()).thenReturn(configured);
        return client;
    }

    private static WebSearchResult result(String url) {
        return new WebSearchResult("t", url, "s");
    }

    @Test
    void primaryResultShortCircuitsSecondary() {
        WebSearchClient primary = client("tavily", true);
        WebSearchClient secondary = client("bocha", true);
        when(primary.search("q", SearchFreshness.WEEK)).thenReturn(List.of(result("https://a")));

        WebSearchService service = new WebSearchService(List.of(secondary, primary), "tavily,bocha");

        assertThat(service.search("q")).hasSize(1);
        verify(secondary, never()).search(anyString(), any(SearchFreshness.class));
    }

    @Test
    void fallsBackToSecondaryWhenPrimaryReturnsEmpty() {
        WebSearchClient primary = client("tavily", true);
        WebSearchClient secondary = client("bocha", true);
        when(primary.search("q", SearchFreshness.WEEK)).thenReturn(List.of());
        when(secondary.search("q", SearchFreshness.WEEK)).thenReturn(List.of(result("https://b")));

        WebSearchService service = new WebSearchService(List.of(primary, secondary), "tavily,bocha");

        assertThat(service.search("q")).hasSize(1);
        assertThat(service.search("q").get(0).url()).isEqualTo("https://b");
    }

    @Test
    void skipsUnconfiguredProviders() {
        WebSearchClient unconfigured = client("tavily", false);
        WebSearchClient fallback = client("bocha", true);
        when(fallback.search("q", SearchFreshness.WEEK)).thenReturn(List.of(result("https://b")));

        WebSearchService service = new WebSearchService(List.of(unconfigured, fallback), "tavily,bocha");

        assertThat(service.search("q")).hasSize(1);
        verify(unconfigured, never()).search(anyString(), any(SearchFreshness.class));
    }

    @Test
    void orderPropertyControlsPriority() {
        WebSearchClient bocha = client("bocha", true);
        WebSearchClient tavily = client("tavily", true);
        when(bocha.search("q", SearchFreshness.WEEK)).thenReturn(List.of(result("https://bocha")));
        when(tavily.search("q", SearchFreshness.WEEK)).thenReturn(List.of(result("https://tavily")));

        WebSearchService bochaFirst = new WebSearchService(List.of(tavily, bocha), "bocha,tavily");
        assertThat(bochaFirst.providerOrder()).containsExactly("bocha", "tavily");
        assertThat(bochaFirst.search("q").get(0).url()).isEqualTo("https://bocha");

        WebSearchService defaultOrder = new WebSearchService(List.of(tavily, bocha), "tavily,bocha");
        assertThat(defaultOrder.providerOrder()).containsExactly("tavily", "bocha");
    }

    @Test
    void blankQueryReturnsEmptyWithoutCallingProviders() {
        WebSearchClient primary = client("tavily", true);

        WebSearchService service = new WebSearchService(List.of(primary), "tavily");

        assertThat(service.search("   ")).isEmpty();
        verify(primary, never()).search(anyString(), any(SearchFreshness.class));
    }

    @Test
    void allEmptyReturnsEmpty() {
        WebSearchClient primary = client("tavily", true);
        WebSearchClient secondary = client("bocha", true);
        when(primary.search("q", SearchFreshness.WEEK)).thenReturn(List.of());
        when(secondary.search("q", SearchFreshness.WEEK)).thenReturn(List.of());

        WebSearchService service = new WebSearchService(List.of(primary, secondary), "tavily,bocha");

        assertThat(service.search("q")).isEmpty();
    }

    /** 时间窗过窄（近一天）搜不到时，应放宽到近一月再试，而不是直接返回空。 */
    @Test
    void narrowFreshnessRelaxesToMonthWhenEmpty() {
        WebSearchClient primary = client("bocha", true);
        when(primary.search("q", SearchFreshness.DAY)).thenReturn(List.of());
        when(primary.search("q", SearchFreshness.MONTH)).thenReturn(List.of(result("https://fresh")));

        WebSearchService service = new WebSearchService(List.of(primary), "bocha");

        List<WebSearchResult> results = service.search("q", SearchFreshness.DAY);
        assertThat(results).hasSize(1);
        assertThat(results.get(0).url()).isEqualTo("https://fresh");
        verify(primary).search("q", SearchFreshness.DAY);
        verify(primary).search("q", SearchFreshness.MONTH);
    }

    /** 调用方指定的时间窗必须原样传给搜索源，不能被静默改回 noLimit。 */
    @Test
    void passesRequestedFreshnessToProvider() {
        WebSearchClient primary = client("bocha", true);
        when(primary.search("q", SearchFreshness.DAY)).thenReturn(List.of(result("https://a")));

        WebSearchService service = new WebSearchService(List.of(primary), "bocha");
        service.search("q", SearchFreshness.DAY);

        verify(primary).search("q", SearchFreshness.DAY);
    }
}

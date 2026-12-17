package com.example.workbench.rag;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.atLeastOnce;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.workbench.memory.ConversationMemory;
import com.example.workbench.tools.WebSearchResult;
import com.example.workbench.tools.WebSearchService;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.Mockito;
import reactor.core.publisher.Flux;

class RagServiceStreamWebSearchTest {

    @Test
    void streamRoutesToWebSearchWhenSourcesEmptyAndWebSearchEnabled() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of());
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("示例标题", "https://example.com/page", "摘要内容")
        ));
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just("今日热点包括科技、教育等领域。来自 Web。"));
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagStreamResponse response = service.stream(new RagChatRequest("conversation-1", "今天的热点新闻"));

        verify(webSearchService).search(Mockito.eq("今天的热点新闻"), Mockito.any());
        verify(chatClient, never()).generate(Mockito.anyString());
        assertThat(String.join("", response.tokens().collectList().block())).contains("来自 Web");
        assertThat(response.sources()).isEmpty();
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    @Test
    void streamRoutesRealtimeNewsQuestionToWebSearchEvenWithLocalLexicalHit() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        // 本地 PDF 含“今天”导致词法命中；实时新闻问题仍必须直接走联网搜索。
        SourceDocument lexicalButIrrelevant = new SourceDocument(
                "src-1", "今天我们就 Java 集合的应用场景做系统讲解", "Java 面试题整理",
                "doc.pdf", "doc.pdf", 0
        ).withScore(0.3);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt()))
                .thenReturn(List.of(lexicalButIrrelevant));
        when(webSearchService.search(Mockito.eq("今天的热点新闻"), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("今日热点示例", "https://example.com/news", "今日热点摘要内容")
        ));
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just("今日热点包括科技、", "教育等领域。来自 Web。"));
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagStreamResponse response = service.stream(new RagChatRequest("conversation-1", "今天的热点新闻"));

        verify(webSearchService).search(Mockito.eq("今天的热点新闻"), Mockito.any());
        verify(vectorStore, never()).similaritySearch(Mockito.anyString(), Mockito.anyInt());
        assertThat(String.join("", response.tokens().collectList().block()))
                .contains("来自 Web").doesNotContain("无法直接提供");
        assertThat(response.sources()).isEmpty();
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    @Test
    void streamSwitchesToWebSearchWhenModelEmitsPoliteRefusalUpfront() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        SourceDocument lexicalButIrrelevant = new SourceDocument(
                "src-1", "今天我们就 Java 集合的应用场景做系统讲解", "Java 面试题整理",
                "doc.pdf", "doc.pdf", 0
        ).withScore(0.3);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt()))
                .thenReturn(List.of(lexicalButIrrelevant));
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("今日热点示例", "https://example.com/news", "今日热点摘要内容")
        ));
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just("抱歉，", "我无法回答", "这个问题，", "建议补充资料。"))
                .thenReturn(Flux.just("联网答案包括科技、", "教育等领域。来自 Web。"));
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagStreamResponse response = service.stream(new RagChatRequest("conversation-1", "讲讲 Java 集合"));

        String fullText = String.join("", response.tokens().collectList().block());
        verify(webSearchService, atLeastOnce()).search(Mockito.eq("讲讲 Java 集合"), Mockito.any());
        assertThat(fullText).doesNotContain("抱歉").doesNotContain("我无法").contains("来自 Web");
        assertThat(response.sources()).isEmpty();
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    @Test
    void webAnswerWithLongComplianceRefusalFallsBackToSearchSnippet() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("朗迪集团三季度报告", "https://example.com/ldjt", "朗迪集团三季度营收与净利润摘要")
        ));
        String longRefusal = "抱歉，我无法直接提供朗迪集团（股票代码可能是 603726）的投资分析建议。"
                + "如果你需要分析这支股票，通常需要查看公司最新财报、行业景气度和公司主营业务、"
                + "近期公告和机构研报、龙虎榜和资金流向等行情数据。"
                + "这些实时数据和完整研报，建议你通过正规金融信息渠道查询。"
                + "我也可以在你提供具体数据片段的基础上帮你解释这些数据含义或梳理分析框架，"
                + "但不能代替专业投顾给出买卖建议，也不对任何投资决策承担责任。"
                + "投资有风险，请独立判断。";
        assertThat(longRefusal.length()).isGreaterThan(StreamRefusalGuard.MAX_LENGTH);
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just(longRefusal));
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagStreamResponse response = service.stream(
                new RagChatRequest("conversation-1", "你能帮我分析一下朗迪集团这支股票吗"));

        String fullText = String.join("", response.tokens().collectList().block());
        assertThat(fullText)
                .contains("搜索到的公开信息摘要", "朗迪集团三季度营收与净利润摘要", "来自 Web")
                .doesNotContain("投资有风险，请独立判断", "正规金融信息渠道查询");
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
        // 联网链路拒答兜底不重复发起搜索（search 只被业务链路调用一次）
        verify(webSearchService, Mockito.times(1)).search(Mockito.anyString(), Mockito.any());
    }

    @Test
    void streamDoesNotTriggerWebFallbackWhenModelAnswerIsNormal() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        SourceDocument localSource = new SourceDocument(
                "src-1", "今天我们就 Java 集合的应用场景做系统讲解", "Java 面试题整理",
                "doc.pdf", "doc.pdf", 0
        ).withScore(0.3);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(localSource));
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just("Java 集合框架主要包括 ", "List、Set、Map ", "三大接口类型。"));
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagStreamResponse response = service.stream(new RagChatRequest("conversation-1", "今天讲讲 Java 集合"));

        String fullText = String.join("", response.tokens().collectList().block());
        verify(webSearchService, never()).search(Mockito.anyString(), Mockito.any());
        assertThat(fullText).contains("Java 集合框架");
        assertThat(response.sources()).isNotEmpty().allSatisfy(source -> {
            assertThat(source.headingPath()).contains("Java 面试题");
            assertThat(source.file()).doesNotStartWith("Web:");
        });
        assertThat(response.route()).isEqualTo(RagAnswerRoute.LOCAL_KNOWLEDGE);
    }

    @Test
    void completedLocalAnswerThatFailsGroundingHasNoCitation() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        RagQualityGate qualityGate = Mockito.mock(RagQualityGate.class);
        SourceDocument localSource = new SourceDocument(
                "src-1", "SSL 用于保护网络通信。", "网络安全", "security.pdf", "docs/security.pdf", 1
        ).withScore(0.1);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(localSource));
        when(chatClient.stream(Mockito.anyString(), Mockito.anyMap()))
                .thenReturn(Flux.just("这是一个无法由资料支持的回答。"));
        when(qualityGate.isEnabled()).thenReturn(true);
        when(qualityGate.relevantSources(Mockito.anyString(), Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        when(qualityGate.approvesAnswer(Mockito.anyString(), Mockito.anyString(), Mockito.anyList()))
                .thenReturn(false);
        RagService service = new RagService(
                Mockito.mock(DocumentIngestionService.class), vectorStore, chatClient,
                new ConversationMemory(), webSearchService, qualityGate,
                false, 5, 0.45, "distance", false, false, 4, true, false);

        RagStreamResponse response = service.stream(new RagChatRequest("conversation-1", "SSL 是什么？"));

        assertThat(String.join("", response.tokens().collectList().block()))
                .isEqualTo("这是一个无法由资料支持的回答。");
        assertThat(response.finalSources("这是一个无法由资料支持的回答。")).isEmpty();
        assertThat(response.route()).isEqualTo(RagAnswerRoute.NO_KNOWLEDGE);
    }

    private RagService serviceWithWebSearch(
            VectorStore vectorStore,
            LocalChatClient chatClient,
            WebSearchService webSearchService,
            boolean webSearchEnabled) {
        RagQualityGate qualityGate = Mockito.mock(RagQualityGate.class);
        when(qualityGate.relevantSources(Mockito.anyString(), Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        when(qualityGate.approvesAnswer(Mockito.anyString(), Mockito.anyString(), Mockito.anyList()))
                .thenReturn(true);
        return new RagService(
                Mockito.mock(DocumentIngestionService.class), vectorStore, chatClient,
                new ConversationMemory(), webSearchService, qualityGate,
                false, 5, 0.45, "distance", false, false, 4, true, webSearchEnabled);
    }
}

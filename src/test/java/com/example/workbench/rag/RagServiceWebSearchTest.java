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

/**
 * 锁定 {@code sources.isEmpty()} 分支的联网搜索路由：开启 webSearch 时必须调用博查，
 * 不开启时保持原 modelFallback 行为。
 */
class RagServiceWebSearchTest {

    @Test
    void emptySourcesRoutesToWebSearchWhenWebSearchEnabled() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of());
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("示例标题", "https://example.com/page", "摘要内容")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("基于联网搜索的回答");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "2026年9月9日新闻"));

        verify(webSearchService).search(Mockito.eq("2026年9月9日新闻"), Mockito.any());
        verify(chatClient, never()).generate(Mockito.anyString());
        verify(chatClient, never()).call(Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap());
        assertThat(response.answer()).contains("基于联网搜索的回答");
        // 联网搜索答案不再透出博查 URL 引用（前端展示"Web: ..."无意义）
        assertThat(response.sources()).isEmpty();
    }

    @Test
    void emptySourcesFallsBackToModelWhenWebSearchDisabled() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of());
        when(chatClient.generate(Mockito.anyString())).thenReturn("纯模型直答的回答，包含足够字数的内容以通过校验。");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, false);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "2026年9月9日新闻"));

        verify(webSearchService, never()).search(Mockito.anyString(), Mockito.any());
        verify(chatClient, atLeastOnce()).generate(Mockito.anyString());
        assertThat(response.answer()).contains("纯模型直答").contains("通用大模型知识");
        assertThat(response.sources()).isEmpty();
    }

    @Test
    void evaluationPathSkipsWebSearchEvenWhenGloballyEnabled() {
        // 评测链路显式关闭联网兜底：门禁只衡量本地知识库能力，不能靠联网搜索凑答案。
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of());
        when(chatClient.generate(Mockito.anyString())).thenReturn("纯模型直答的回答，包含足够字数的内容以通过校验。");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chatForEvaluation(
                new RagChatRequest("eval-case-1", "手册目录中数据源管理在哪一页"),
                new RagChatOptions(false, false, false));

        verify(webSearchService, never()).search(Mockito.anyString(), Mockito.any());
        assertThat(response.sources()).isEmpty();
    }

    @Test
    void evaluationPathSkipsAnswerGroundingGate() {
        // 评测链路旁路答案接地质量门：质量门 LLM 裁决有抖动，会把有依据的答案误判 FAIL
        // 并强转兜底清空 sources，污染评测指标（线上聊天行为不变，质量门仍然生效）。
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(
                new SourceDocument("doc-1", "转换：主要用于数据的处理，是数据流的基础。作业：作业是更加高级的操作，是步骤流。",
                        "kellte手册", "kellte开发指导说明书.docx", "docs/kellte.docx", 4)));
        when(chatClient.call(Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("转换负责数据流处理，作业负责流程控制，作业比转换更高级。");
        RagQualityGate qualityGate = Mockito.mock(RagQualityGate.class);
        when(qualityGate.relevantSources(Mockito.anyString(), Mockito.anyList()))
                .thenAnswer(invocation -> invocation.getArgument(1));
        when(qualityGate.approvesAnswer(Mockito.anyString(), Mockito.anyString(), Mockito.anyList()))
                .thenReturn(false);
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true, qualityGate);

        RagChatResponse response = service.chatForEvaluation(
                new RagChatRequest("eval-case-2", "Kettle 里转换和作业有什么区别？"),
                new RagChatOptions(false, false, false, false));

        // 质量门的 LLM 裁决（候选筛选 + 答案接地）都不应被调用：
        // 即使它要判 FAIL/KEEP:none，评测链路也直接采信本地规则过滤后的候选与生成答案。
        verify(qualityGate, never()).relevantSources(Mockito.anyString(), Mockito.anyList());
        verify(qualityGate, never()).approvesAnswer(Mockito.anyString(), Mockito.anyString(), Mockito.anyList());
        assertThat(response.sources()).isNotEmpty();
        assertThat(response.answer()).contains("转换");
    }

    /**
     * 线上实证回归：问「我需要你根据最新的相关信息帮我分析这支股票」时，旧词表只认
     * 「时间词 + 新闻/热点」，于是走了本地 RAG，拿无关 PDF 作答并宣称「我无法获取实时行情」。
     * 现在这类「最新 + 股票/行情」必须直接联网。
     */
    @Test
    void realtimeWordingWithStockTopicRoutesToWebSearch() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("春兴精工最新公告", "https://example.com/stock", "最新公告与行情摘要")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("根据最新公告与行情给出的分析");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);
        String question = "我需要你根据最新的相关信息帮我分析这支股票";

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", question));

        verify(webSearchService).search(Mockito.eq(question), Mockito.any());
        assertThat(response.answer()).contains("最新公告");
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    /** 明确指向本地文档的问题，即使带「最新/公告」也要读知识库，不能被时效词带走。 */
    @Test
    void localDocumentQuestionStaysOnLocalRetrieval() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(
                new SourceDocument("doc-1", "最新公告：本季度营收同比增长百分之二十。",
                        "财报", "财报.pdf", "docs/report.pdf", 3)));
        when(chatClient.call(Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("这份文档里的最新公告是本季度营收同比增长百分之二十。");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "这份文档里最新的公告是什么"));

        verify(webSearchService, never()).search(Mockito.anyString(), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.LOCAL_KNOWLEDGE);
    }

    /**
     * 线上实证回归：问「春兴精工最近怎么样」时没有「新闻/股价」等强时效主题词，
     * 旧判定只看「时间词 × 主题词」，于是走了本地、拿无关 PDF 空答。
     * 现在「时间词 × 评价诉求（怎么样/分析一下）」也判定为需要最新信息。
     */
    @Test
    void recentWordingWithJudgementRoutesToWebSearch() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("春兴精工近期动态", "https://example.com/cxjg", "近期公告与机构调研摘要")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("春兴精工近期公告显示…");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);
        String question = "春兴精工最近怎么样";

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", question));

        verify(webSearchService).search(Mockito.eq(question), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    /** 强时效主题词 × 评价诉求同样走联网：「A股财报怎么看」不该拿无关 PDF 硬答。 */
    @Test
    void topicWithJudgementRoutesToWebSearch() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("A股财报解读", "https://example.com/report", "最新财报解读")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("从最新财报看…");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "A股财报怎么看"));

        verify(webSearchService).search(Mockito.eq("A股财报怎么看"), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    /**
     * 全自动联网的边界：本地代码问题即使带「现在/分析一下」也不能被带去搜网，
     * 否则「分析一下这段代码」这种纯本地诉求会被网络噪声污染。
     */
    @Test
    void localCodeQuestionStaysOnLocalRetrieval() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(
                new SourceDocument("doc-1", "这段代码的职责是把订单对象转换成发票对象，并校验金额。",
                        "订单服务", "order.md", "docs/order.md", 2)));
        when(chatClient.call(Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("这段代码负责订单转发票。");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "现在帮我分析一下这段代码"));

        verify(webSearchService, never()).search(Mockito.anyString(), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.LOCAL_KNOWLEDGE);
    }

    /**
     * 「类/方法」这类泛词不能算本地文档指向，否则「最近有什么新的政策类新闻」会被误判成本地问题。
     * 这里锁住：本地线索词必须是明确的技术/文档指向（代码、函数、接口、报错…），不能放单字泛词。
     */
    @Test
    void genericWordsDoNotBlockWebSearch() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("最新政策类新闻", "https://example.com/policy", "政策动态摘要")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("近期政策动态包括…");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(new RagChatRequest("conversation-1", "最近有什么新的政策类新闻"));

        verify(webSearchService).search(Mockito.eq("最近有什么新的政策类新闻"), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
    }

    /** API/MCP 调用方显式指定 webSearch=true 时，跳过自动判定直接联网（界面已无此开关）。 */
    @Test
    void explicitWebSearchFlagForcesWebSearch() {
        VectorStore vectorStore = Mockito.mock(VectorStore.class);
        LocalChatClient chatClient = Mockito.mock(LocalChatClient.class);
        WebSearchService webSearchService = Mockito.mock(WebSearchService.class);
        when(vectorStore.similaritySearch(Mockito.anyString(), Mockito.anyInt())).thenReturn(List.of(
                new SourceDocument("doc-1", "转换负责数据流，作业负责步骤流。",
                        "kettle手册", "kettle.docx", "docs/kettle.docx", 4)));
        when(webSearchService.search(Mockito.anyString(), Mockito.any())).thenReturn(List.of(
                new WebSearchResult("Kettle 最新版本", "https://example.com/kettle", "最新版本说明")
        ));
        when(chatClient.callWithWebResults(
                Mockito.anyString(), Mockito.anyList(), Mockito.anyList(), Mockito.anyMap()))
                .thenReturn("联网查到的 Kettle 最新版本说明");
        RagService service = serviceWithWebSearch(vectorStore, chatClient, webSearchService, true);

        RagChatResponse response = service.chat(
                new RagChatRequest("conversation-1", null, null, "Kettle 转换和作业的区别", true));

        verify(webSearchService).search(Mockito.eq("Kettle 转换和作业的区别"), Mockito.any());
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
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
        return serviceWithWebSearch(vectorStore, chatClient, webSearchService, webSearchEnabled, qualityGate);
    }

    private RagService serviceWithWebSearch(
            VectorStore vectorStore,
            LocalChatClient chatClient,
            WebSearchService webSearchService,
            boolean webSearchEnabled,
            RagQualityGate qualityGate) {
        return new RagService(
                Mockito.mock(DocumentIngestionService.class),
                vectorStore,
                chatClient,
                new ConversationMemory(),
                webSearchService,
                qualityGate,
                false,
                5,
                0.45,
                "distance",
                false,
                false,
                4,
                true,
                webSearchEnabled
        );
    }
}
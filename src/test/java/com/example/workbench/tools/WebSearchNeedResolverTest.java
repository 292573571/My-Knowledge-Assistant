package com.example.workbench.tools;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** 联网判定收敛到单一工具后，RAG 与教学模式共用这些边界。 */
class WebSearchNeedResolverTest {

    @Test
    void freshQuestionNeedsWeb() {
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("今天的热点新闻")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("春兴精工最近怎么样")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("A股财报怎么看")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("现在值得买吗")).isTrue();
    }

    @Test
    void localDocumentOrCodeStaysLocal() {
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("这份文档里最新的公告是什么")).isFalse();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("现在帮我分析一下这段代码")).isFalse();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("请解释这个接口的最新配置")).isFalse();
    }

    @Test
    void genericWordsDoNotBlockFreshQuestion() {
        // 「类/方法/配置」这类单字或泛词不能作为本地文档指向。
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("最近有什么新的政策类新闻")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("最新股价怎么看")).isTrue();
    }

    @Test
    void aloneJudgementWordDoesNotTrigger() {
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("帮我分析一下")).isFalse();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("这个问题怎么看")).isFalse();
    }

    @Test
    void freshnessWindowFollowsTimeWord() {
        assertThat(WebSearchNeedResolver.freshnessFor("今天的新闻")).isEqualTo(SearchFreshness.DAY);
        assertThat(WebSearchNeedResolver.freshnessFor("刚刚发布的消息")).isEqualTo(SearchFreshness.DAY);
        assertThat(WebSearchNeedResolver.freshnessFor("最新的股价")).isEqualTo(SearchFreshness.WEEK);
        assertThat(WebSearchNeedResolver.freshnessFor("财报怎么看")).isEqualTo(SearchFreshness.WEEK);
    }

    @Test
    void followUpBorrowsFreshQuestionFromHistory() {
        // 纯追问本身不含实体，借用上一轮真正含时效信息的问题作为搜索词。
        String effective = WebSearchNeedResolver.effectiveQuestion(
                "还有吗", List.of("春兴精工最近怎么样", "它是什么时候成立的"));
        assertThat(effective).isEqualTo("春兴精工最近怎么样");
        assertThat(WebSearchNeedResolver.needsFreshWebInfo(effective)).isTrue();
    }

    @Test
    void followUpWithoutFreshHistoryStaysAsIs() {
        // 历史里没有时效问题，或追问本来就可能自带时效信息时，不改变问题。
        assertThat(WebSearchNeedResolver.effectiveQuestion(
                "还有吗", List.of("这段代码怎么优化", "Java 内存模型是什么"))).isEqualTo("还有吗");
        assertThat(WebSearchNeedResolver.effectiveQuestion("今天的热点新闻", List.of("还有吗")))
                .isEqualTo("今天的热点新闻");
        assertThat(WebSearchNeedResolver.effectiveQuestion("还有吗", List.of())).isEqualTo("还有吗");
    }

    @Test
    void nonFollowUpQuestionNeverBorrowsHistory() {
        // 有实义的非追问即使不触发联网，也不能借用历史，避免把无关问题带去联网。
        assertThat(WebSearchNeedResolver.effectiveQuestion(
                "讲讲 Java 集合", List.of("春兴精工最近怎么样"))).isEqualTo("讲讲 Java 集合");
    }

    @Test
    void priceMovementQuestionCountsAsFresh() {
        // 涨跌异动本身就是时效问题，即使没有时间词也要联网，否则指代改写后仍不肯搜。
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("春兴精工为什么涨")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("它为什么跌了")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("涨停了吗")).isTrue();
        assertThat(WebSearchNeedResolver.needsFreshWebInfo("这只股票怎么涨这么多")).isTrue();
    }

    @Test
    void referentialQuestionNeedsStandaloneRewrite() {
        // 含指代词、无实体的问句需要模型改写补全实体再搜。
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("它为什么涨")).isTrue();
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("这家公司怎么看")).isTrue();
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("该股票最近怎么样")).isTrue();
        // 有具体实体、纯本地文档/代码问题不需要改写。
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("春兴精工最近怎么样")).isFalse();
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("讲讲 Java 集合")).isFalse();
        assertThat(WebSearchNeedResolver.needsStandaloneRewrite("这个接口怎么配置")).isFalse();
    }
}

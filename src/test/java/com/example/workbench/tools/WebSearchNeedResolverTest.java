package com.example.workbench.tools;

import static org.assertj.core.api.Assertions.assertThat;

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
}

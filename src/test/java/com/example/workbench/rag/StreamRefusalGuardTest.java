package com.example.workbench.rag;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

/**
 * 「模型礼貌拒绝」判定口径：短答案 + 开头命中模板词才算拒绝。
 * 判定放宽会把正常回答误切到联网搜索，收紧则用户继续收到拒绝话术，两种都是线上事故。
 */
class StreamRefusalGuardTest {

    @Test
    @DisplayName("短拒绝话术判定为礼貌拒绝")
    void detectsShortRefusal() {
        assertThat(StreamRefusalGuard.isPoliteRefusal("抱歉，我无法回答这个问题。")).isTrue();
        assertThat(StreamRefusalGuard.isPoliteRefusal("抱歉，我无法提供相关信息，建议您补充资料。")).isTrue();
        assertThat(StreamRefusalGuard.isPoliteRefusal("知识库中没有相关内容。")).isTrue();
        assertThat(StreamRefusalGuard.isPoliteRefusal("今天的实时热点新闻无法直接提供，建议关注新闻平台。")).isTrue();
    }

    /**
     * 线上实证：模型回答「结论：作为AI，我无法获取实时的股票行情和最新公告…」时，
     * 旧模板词表没有「无法获取」，于是这段拒绝话术被当成正常回答直接展示给用户。
     */
    @Test
    @DisplayName("「无法获取实时/最新」类拒绝话术必须识别")
    void detectsCannotFetchRealtimeWording() {
        String answer = "结论：作为AI，我无法获取实时的股票行情和最新公告，因此无法对春兴精工给出准确的最新分析。"
                + "不过我可以基于公开数据和一般分析方法，为你梳理需要关注的关键点。";
        assertThat(answer.length()).isLessThan(StreamRefusalGuard.MAX_LENGTH);
        assertThat(StreamRefusalGuard.isPoliteRefusal(answer)).isTrue();
        assertThat(StreamRefusalGuard.isPoliteRefusal("我无法获取最新的行情数据。")).isTrue();
        assertThat(StreamRefusalGuard.isPoliteRefusal("我没有实时数据，只能提供历史信息。")).isTrue();
    }

    @Test
    @DisplayName("联网专用判定：超过通用字数上限的合规拒答话术仍判为拒绝")
    void webRuleDetectsLongComplianceRefusal() {
        String answer = "抱歉，我无法直接提供朗迪集团（股票代码可能是 603726）的投资分析建议。"
                + "如果你需要分析这支股票，通常需要查看：公司最新财报、行业景气度和公司主营业务、"
                + "近期公告和机构研报、龙虎榜和资金流向等行情数据。"
                + "这些实时数据和完整研报，建议你通过正规金融信息渠道查询。"
                + "我也可以在你提供具体数据片段的基础上帮你解释这些数据含义或梳理分析框架，"
                + "但不能代替专业投顾给出买卖建议，也不对任何投资决策承担责任。"
                + "投资有风险，请独立判断。";

        assertThat(answer.length()).isGreaterThan(StreamRefusalGuard.MAX_LENGTH);
        assertThat(StreamRefusalGuard.isPoliteRefusal(answer)).isFalse();
        assertThat(StreamRefusalGuard.isPoliteRefusalForWeb(answer)).isTrue();
    }

    @Test
    @DisplayName("正常回答不判为拒绝")
    void keepsNormalAnswer() {
        assertThat(StreamRefusalGuard.isPoliteRefusal("RAG 的核心流程是文档导入、切片、向量化、检索与生成。")).isFalse();
        assertThat(StreamRefusalGuard.isPoliteRefusal("")).isFalse();
        assertThat(StreamRefusalGuard.isPoliteRefusal(null)).isFalse();
    }

    @Test
    @DisplayName("超过总长上限的长答案一律不判拒绝，避免正文谦词误伤")
    void ignoresLongAnswerEvenWithMarker() {
        String longAnswer = "抱歉让您久等了。" + "这是一段足够长的正常技术回答。".repeat(30);

        assertThat(longAnswer.length()).isGreaterThan(StreamRefusalGuard.MAX_LENGTH);
        assertThat(StreamRefusalGuard.isPoliteRefusal(longAnswer)).isFalse();
    }

    @Test
    @DisplayName("模板词只在前 100 字内生效")
    void markerOnlyCheckedInHead() {
        String answer = "本文介绍检索增强生成的流程。" + "细节描述。".repeat(25) + "抱歉，无法进一步展开。";

        assertThat(answer.length()).isLessThan(StreamRefusalGuard.MAX_LENGTH);
        assertThat(StreamRefusalGuard.isPoliteRefusal(answer)).isFalse();
    }

    @Test
    @DisplayName("正常流原样透传，不触发联网兜底")
    void passesThroughNormalStream() {
        Flux<String> base = Flux.just("RAG 的核心流程是", "文档导入与检索。");
        RagStreamResponse response = new RagStreamResponse(base, List.of(), RagAnswerRoute.LOCAL_KNOWLEDGE);
        AtomicInteger fallbackCalls = new AtomicInteger();

        StreamRefusalGuard.arm(base, response, "c-normal", () -> {
            fallbackCalls.incrementAndGet();
            return new RagStreamResponse(Flux.just("web"), List.of(), RagAnswerRoute.WEB_FALLBACK);
        }, log);

        assertThat(response.tokens().collectList().block())
                .containsExactly("RAG 的核心流程是", "文档导入与检索。");
        assertThat(fallbackCalls).hasValue(0);
        assertThat(response.route()).isEqualTo(RagAnswerRoute.LOCAL_KNOWLEDGE);
    }

    @Test
    @DisplayName("短拒绝话术在流结束时命中，整条流切换为联网结果")
    void switchesToWebOnShortRefusal() {
        Flux<String> base = Flux.just("抱歉，我无法回答", "这个问题。");
        RagStreamResponse response = new RagStreamResponse(base, List.of(), RagAnswerRoute.LOCAL_KNOWLEDGE);
        AtomicInteger fallbackCalls = new AtomicInteger();

        StreamRefusalGuard.arm(base, response, "c-short", () -> {
            fallbackCalls.incrementAndGet();
            return new RagStreamResponse(Flux.just("联网答案"), List.of(), RagAnswerRoute.WEB_FALLBACK);
        }, log);

        assertThat(response.tokens().collectList().block()).containsExactly("联网答案");
        assertThat(fallbackCalls).hasValue(1);
        assertThat(response.route()).isEqualTo(RagAnswerRoute.WEB_FALLBACK);
        assertThat(response.sources()).isEmpty();
    }

    @Test
    @DisplayName("探针达到 30 字即触发切换，不必等整条流结束")
    void switchesOnceProbeReachesThreshold() {
        String refusal = "抱歉，我无法回答这个问题，建议您补充相关资料后再重新提问，谢谢。";
        assertThat(refusal.length()).isGreaterThan(StreamRefusalGuard.PROBE_LENGTH);
        Flux<String> base = Flux.fromArray(refusal.split(""));
        RagStreamResponse response = new RagStreamResponse(base, List.of(), RagAnswerRoute.LOCAL_KNOWLEDGE);
        AtomicInteger fallbackCalls = new AtomicInteger();

        StreamRefusalGuard.arm(base, response, "c-probe", () -> {
            fallbackCalls.incrementAndGet();
            return new RagStreamResponse(Flux.just("联网答案"), List.of(), RagAnswerRoute.WEB_FALLBACK);
        }, log);

        assertThat(response.tokens().collectList().block()).containsExactly("联网答案");
        assertThat(fallbackCalls).hasValue(1);
    }

    private static final org.slf4j.Logger log =
            org.slf4j.LoggerFactory.getLogger(StreamRefusalGuardTest.class);
}

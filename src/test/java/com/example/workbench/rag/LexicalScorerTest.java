package com.example.workbench.rag;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/**
 * 词法弱词过滤的回归测试。
 *
 * <p>线上真实故障：用户追问「还有吗？」（含弱词「还有」），而知识库里一份 Java 面试题 PDF
 * 恰好有 12 个切片正文包含「还有」。旧实现把 2 字窗口「还有」当成有效命中，判定「本地知识充分」，
 * 于是跳过联网兜底，把无关 PDF 塞进 prompt，模型只能基于风马牛不相及的资料给出泛泛而谈的答案。
 *
 * <p>这两条断言锁定：弱词既不贡献排序分数，也不能作为「知识是否充分」的证据；
 * 而真正的实词（人名、产品名、专业词）仍要正常命中，不能误伤。</p>
 */
class LexicalScorerTest {

    @Test
    void weakTermAloneNeverCountsAsHitEvenIfPresentInContent() {
        assertThat(LexicalScorer.longestMatchedLength("还有", "本文档还有更多配置说明")).isZero();
        assertThat(LexicalScorer.matchScore("还有", "本文档还有更多配置说明")).isZero();
    }

    @Test
    void followUpQuestionDoesNotMatchIrrelevantDocumentThatHappensToContainTheWeakWord() {
        String followUp = "还有吗";
        String irrelevantJavaPdfChunk = "除了基本类型，Java 还有包装类型，后面还有集合框架等内容。";

        assertThat(LexicalScorer.sharesSignificantTerm(followUp, irrelevantJavaPdfChunk)).isFalse();
        assertThat(LexicalScorer.matchScore(followUp, irrelevantJavaPdfChunk)).isZero();
    }

    @Test
    void realTermsStillMatchSoGenuineKnowledgeIsNotLost() {
        String content = "春兴精工主营精密铝合金结构件，涉及通信、汽车等领域。";

        assertThat(LexicalScorer.sharesSignificantTerm("春兴精工还有哪些风险", content)).isTrue();
        assertThat(LexicalScorer.matchScore("春兴精工还有哪些风险", content)).isPositive();
    }

    @Test
    void weakWordInsideGenuineQuestionDoesNotMaskTheRealTerm() {
        // 「Redis 还有哪些淘汰策略」里，弱词「还有」被过滤，但实词「淘汰」应命中。
        String content = "Redis 支持多种淘汰策略，包括 LRU 与 LFU。";

        assertThat(LexicalScorer.sharesSignificantTerm("Redis 还有哪些淘汰策略", content)).isTrue();
    }
}

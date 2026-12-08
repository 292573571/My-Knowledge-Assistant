package com.example.workbench.rag;

import com.example.workbench.memory.ChatMessage;
import java.util.LinkedList;
import java.util.List;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

/**
 * 统一管理送入模型的提示词预算。
 *
 * <p>此前学习助手用硬编码的 24000 字符做截断，历史消息却按「最近 4 轮全文」注入，
 * 两者都没有和模型真实上下文窗口挂钩：一条 2 万多字的消息会在下一轮被完整重复带上，
 * 再叠加检索上下文后必然超出厂商限制（400 / 20015）。这里把窗口、输出预留、
 * 检索上下文和历史预算统一算清楚，输入超限时按「保留开头 + 结尾」压缩并显式标注，
 * 历史则按预算从最旧开始裁剪，避免同一段长文本反复撑爆上下文。</p>
 */
@Component
public class PromptBudget {

    /** 中文等 CJK 字符按 1 token 估算，其它字符按 0.3 token 估算，整体偏保守。 */
    private static final double CJK_TOKEN_COST = 1.0;
    private static final double OTHER_TOKEN_COST = 0.3;
    private static final double WHITESPACE_TOKEN_COST = 0.15;
    private static final double HEAD_RATIO = 0.6;

    private final int contextWindowTokens;
    private final int maxOutputTokens;
    private final int safetyTokens;
    private final int ragContextTokens;
    private final int historyBudgetTokens;
    private final int historyMessageMaxTokens;

    public PromptBudget(
            @Value("${app.ai.context-window-tokens:32768}") int contextWindowTokens,
            @Value("${app.ai.max-output-tokens:1800}") int maxOutputTokens,
            @Value("${app.ai.prompt-safety-tokens:1500}") int safetyTokens,
            @Value("${workbench.rag.context.max-tokens:4500}") int ragContextTokens,
            @Value("${app.ai.history-max-tokens:3000}") int historyBudgetTokens,
            @Value("${app.ai.history-message-max-tokens:1500}") int historyMessageMaxTokens
    ) {
        this.contextWindowTokens = Math.max(2048, contextWindowTokens);
        this.maxOutputTokens = Math.max(256, maxOutputTokens);
        this.safetyTokens = Math.max(0, safetyTokens);
        this.ragContextTokens = Math.max(0, ragContextTokens);
        this.historyBudgetTokens = Math.max(0, historyBudgetTokens);
        this.historyMessageMaxTokens = Math.max(128, historyMessageMaxTokens);
    }

    /** 单元测试或直接 new 服务时使用的默认预算，与 application.properties 默认值保持一致。 */
    public static PromptBudget defaults() {
        return new PromptBudget(32768, 1800, 1500, 4500, 3000, 1500);
    }

    public int contextWindowTokens() {
        return contextWindowTokens;
    }

    public int historyBudgetTokens() {
        return historyBudgetTokens;
    }

    /** 单条用户输入可用的 token 预算：窗口 − 输出预留 − 安全余量 − 检索上下文 − 历史预算。 */
    public int inputBudgetTokens() {
        return Math.max(512,
                contextWindowTokens - maxOutputTokens - safetyTokens - ragContextTokens - historyBudgetTokens);
    }

    /** 粗略估算 token 数；宁可高估，避免贴着窗口边界触发厂商 400。 */
    public int estimateTokens(String text) {
        if (text == null || text.isEmpty()) return 0;
        double tokens = 0;
        for (int index = 0; index < text.length(); ) {
            int width = charWidth(text, index);
            tokens += charTokenCost(text, index);
            index += width;
        }
        return (int) Math.ceil(tokens);
    }

    /** 输入超出预算时压缩到预算内；未超出时原样返回。 */
    public Compression compressInput(String text) {
        int budget = inputBudgetTokens();
        int originalTokens = estimateTokens(text);
        if (text == null || originalTokens <= budget) {
            return new Compression(text, false, originalTokens, budget, 0);
        }
        String compressed = truncateToTokens(text, budget);
        int keptChars = Math.max(0, compressed.length() - markerLength(compressed));
        return new Compression(compressed, true, originalTokens, budget,
                Math.max(0, text.length() - keptChars));
    }

    /** 按 token 预算保留开头 60% 与结尾 40%，中间插入显式省略标记。 */
    public String truncateToTokens(String text, int maxTokens) {
        if (text == null || text.isEmpty()) return text;
        if (maxTokens <= 0) return "";
        if (estimateTokens(text) <= maxTokens) return text;

        int headTokens = Math.max(1, (int) Math.floor(maxTokens * HEAD_RATIO));
        int tailTokens = Math.max(1, maxTokens - headTokens);
        int headEnd = prefixEnd(text, headTokens);
        int tailStart = suffixStart(text, tailTokens);
        if (tailStart < headEnd) tailStart = headEnd;

        headEnd = safeBoundary(text, headEnd);
        tailStart = safeBoundary(text, tailStart);
        if (tailStart < headEnd) tailStart = headEnd;

        String head = text.substring(0, headEnd);
        String tail = text.substring(tailStart);
        int omitted = Math.max(0, text.length() - head.length() - tail.length());
        return head + "\n\n…（内容过长，已自动压缩，省略 " + omitted + " 字）…\n\n" + tail;
    }

    /**
     * 按预算裁剪历史消息：从最新往最旧保留，每条先做单条上限压缩，总量超预算即停止。
     * 至少保留最新一条（必要时进一步压缩），避免历史为空导致多轮对话失忆。
     */
    public List<ChatMessage> compressHistory(List<ChatMessage> history) {
        if (history == null || history.isEmpty()) return List.of();
        int remaining = historyBudgetTokens;
        LinkedList<ChatMessage> kept = new LinkedList<>();
        for (int index = history.size() - 1; index >= 0; index--) {
            ChatMessage message = history.get(index);
            if (message == null || message.content() == null || message.content().isBlank()) continue;
            String content = truncateToTokens(message.content(), historyMessageMaxTokens);
            int tokens = estimateTokens(content);
            if (tokens > remaining) {
                if (!kept.isEmpty()) break;
                content = truncateToTokens(content, Math.max(64, remaining));
                tokens = estimateTokens(content);
            }
            remaining -= tokens;
            kept.addFirst(new ChatMessage(message.role(), content));
        }
        return List.copyOf(kept);
    }

    private int markerLength(String compressed) {
        int start = compressed.indexOf("\n\n…（内容过长，已自动压缩，省略 ");
        if (start < 0) return 0;
        int end = compressed.indexOf("）…\n\n", start);
        return end < 0 ? 0 : end + 5 - start;
    }

    private int prefixEnd(String text, int budget) {
        double used = 0;
        int index = 0;
        while (index < text.length()) {
            double cost = charTokenCost(text, index);
            if (used + cost > budget) break;
            used += cost;
            index += charWidth(text, index);
        }
        return index;
    }

    private int suffixStart(String text, int budget) {
        double used = 0;
        int index = text.length();
        while (index > 0) {
            int start = index - 1;
            if (start > 0 && Character.isLowSurrogate(text.charAt(start))
                    && Character.isHighSurrogate(text.charAt(start - 1))) {
                start--;
            }
            double cost = charTokenCost(text, start);
            if (used + cost > budget) break;
            used += cost;
            index = start;
        }
        return index;
    }

    /** 避免在代理对中间切断，产生乱码。 */
    private int safeBoundary(String text, int index) {
        if (index <= 0 || index >= text.length()) return index;
        if (Character.isLowSurrogate(text.charAt(index)) && Character.isHighSurrogate(text.charAt(index - 1))) {
            return index - 1;
        }
        return index;
    }

    private int charWidth(String text, int index) {
        char current = text.charAt(index);
        if (Character.isHighSurrogate(current) && index + 1 < text.length()
                && Character.isLowSurrogate(text.charAt(index + 1))) {
            return 2;
        }
        return 1;
    }

    private double charTokenCost(String text, int index) {
        char value = text.charAt(index);
        if (Character.isHighSurrogate(value) && index + 1 < text.length()
                && Character.isLowSurrogate(text.charAt(index + 1))) {
            return CJK_TOKEN_COST;
        }
        if (isCjk(value)) return CJK_TOKEN_COST;
        if (Character.isWhitespace(value)) return WHITESPACE_TOKEN_COST;
        return OTHER_TOKEN_COST;
    }

    private boolean isCjk(char value) {
        Character.UnicodeScript script;
        try {
            script = Character.UnicodeScript.of(value);
        } catch (IllegalArgumentException exception) {
            return false;
        }
        if (script == Character.UnicodeScript.HAN
                || script == Character.UnicodeScript.HIRAGANA
                || script == Character.UnicodeScript.KATAKANA
                || script == Character.UnicodeScript.HANGUL) {
            return true;
        }
        return (value >= 0x3000 && value <= 0x303F) || (value >= 0xFF00 && value <= 0xFFEF);
    }

    /** 输入压缩结果；{@code compressed=false} 表示原样未动。 */
    public record Compression(String text, boolean compressed, int originalTokens, int budgetTokens,
                              int omittedChars) {
    }
}

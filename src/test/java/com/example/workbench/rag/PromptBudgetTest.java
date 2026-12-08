package com.example.workbench.rag;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.workbench.memory.ChatMessage;
import java.util.List;
import org.junit.jupiter.api.Test;

class PromptBudgetTest {

    private final PromptBudget budget = PromptBudget.defaults();

    @Test
    void estimatesChineseHigherThanAscii() {
        int chinese = budget.estimateTokens("中".repeat(1000));
        int ascii = budget.estimateTokens("a".repeat(1000));

        assertEquals(1000, chinese, 1);
        assertTrue(ascii < 400, "英文按约 0.3 token/字符估算，实际=" + ascii);
    }

    @Test
    void inputBudgetLeavesRoomForRetrievalAndHistory() {
        int expected = 32768 - 1800 - 1500 - 4500 - 3000;
        assertEquals(expected, budget.inputBudgetTokens());
    }

    @Test
    void shortInputNotCompressed() {
        PromptBudget.Compression result = budget.compressInput("短问题");

        assertFalse(result.compressed());
        assertEquals("短问题", result.text());
    }

    @Test
    void longInputKeepsHeadAndTailWithMarker() {
        String input = "中".repeat(30000);

        PromptBudget.Compression result = budget.compressInput(input);

        assertTrue(result.compressed());
        assertTrue(result.text().length() < input.length());
        assertTrue(result.text().contains("已自动压缩"));
        assertTrue(result.omittedChars() > 0);
        assertTrue(budget.estimateTokens(result.text()) <= budget.inputBudgetTokens() + 20);
    }

    @Test
    void historyTrimmedFromOldestAndKeepsNewest() {
        List<ChatMessage> history = List.of(
                new ChatMessage("user", "旧".repeat(5000)),
                new ChatMessage("assistant", "旧回答".repeat(2000)),
                new ChatMessage("user", "最新问题"));

        List<ChatMessage> compressed = budget.compressHistory(history);

        assertFalse(compressed.isEmpty());
        assertEquals("最新问题", compressed.get(compressed.size() - 1).content());
        int tokens = compressed.stream().mapToInt(message -> budget.estimateTokens(message.content())).sum();
        assertTrue(tokens <= budget.historyBudgetTokens());
    }

    @Test
    void historyKeepsAtLeastNewestEvenWhenOverBudget() {
        List<ChatMessage> history = List.of(new ChatMessage("user", "长".repeat(20000)));

        List<ChatMessage> compressed = budget.compressHistory(history);

        assertEquals(1, compressed.size());
        assertTrue(compressed.get(0).content().contains("已自动压缩"));
    }

    @Test
    void truncationDoesNotSplitSurrogatePair() {
        String emoji = "😀".repeat(1000);

        String truncated = budget.truncateToTokens(emoji, 100);

        assertTrue(truncated.length() > 0);
        assertFalse(Character.isLowSurrogate(truncated.charAt(0)));
    }
}

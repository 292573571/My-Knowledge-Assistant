package com.example.workbench.learningassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.example.workbench.rag.PromptBudget;
import org.junit.jupiter.api.Test;

class LearningAssistantInputGuardTest {

    private final LearningAssistantService service =
            new LearningAssistantService(null, null, null, null, null, null, null);
    private final int inputBudget = PromptBudget.defaults().inputBudgetTokens();

    @Test
    void shortMessageKeptAsIs() {
        String input = "帮我看看这段日志";
        assertEquals(input, service.guardModelInput(input));
    }

    @Test
    void messageWithinBudgetKeptAsIs() {
        // 预算按 token 估算，中文 1 字约 1 token；正好等于预算时不应触发压缩。
        String input = "字".repeat(inputBudget);
        assertEquals(input, service.guardModelInput(input));
    }

    @Test
    void longMessageCompressedKeepingHeadAndTail() {
        // 中文按 1 字≈1 token 估算，30000 字必然超过默认预算。
        String input = "中".repeat(30_000);

        String guarded = service.guardModelInput(input);

        assertTrue(guarded.length() < input.length(), "超长输入必须被压缩");
        assertTrue(guarded.startsWith("中".repeat(100)), "必须保留开头内容");
        assertTrue(guarded.endsWith("中".repeat(100)), "必须保留结尾内容");
        assertTrue(guarded.contains("已自动压缩"), "压缩处要有显式标记: " + guarded.length());
        assertFalse(guarded.contains("中间省略"), "旧截断文案不应再出现");
    }
}

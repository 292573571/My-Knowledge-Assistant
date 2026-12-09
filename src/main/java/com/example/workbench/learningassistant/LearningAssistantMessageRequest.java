package com.example.workbench.learningassistant;

import com.example.workbench.agent.TeachingUserLevel;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

public record LearningAssistantMessageRequest(
        @NotBlank(message = "workspaceId 不能为空") @Size(max = 120, message = "workspaceId 不能超过 120 个字符") String workspaceId,
        // 允许「长文本 + 最多 3 张截图 OCR」的组合；真正的模型预算由 PromptBudget 统一压缩。
        @NotBlank(message = "message 不能为空") @Size(max = 60000, message = "message 不能超过 60000 个字符") String message,
        LearningMode mode,
        Long modelId,
        LearningIntent intent,
        TeachingUserLevel userLevel,
        @NotBlank(message = "clientRequestId 不能为空") @Size(max = 100, message = "clientRequestId 不能超过 100 个字符") String clientRequestId,
        // 界面「联网搜索」开关：true 时跳过本地知识库直接联网，解决「最新信息」类问题的滞后。
        Boolean webSearch
) {
    public LearningMode normalizedMode() {
        return mode == null ? LearningMode.AUTO : mode;
    }

    public TeachingUserLevel normalizedUserLevel() {
        return userLevel == null ? TeachingUserLevel.BEGINNER : userLevel;
    }

    public boolean webSearchRequested() {
        return Boolean.TRUE.equals(webSearch);
    }
}

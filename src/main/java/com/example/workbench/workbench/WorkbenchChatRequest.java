package com.example.workbench.workbench;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;

/**
 * 工作台聊天请求。
 *
 * @param webSearch 用户是否显式要求联网搜索（界面开关），透传到 RAG 层强制走联网。
 */
public record WorkbenchChatRequest(
        @Pattern(regexp = "[A-Za-z0-9-]{1,64}", message = "invalid conversationId") String conversationId,
        String mode,
        String workspaceId,
        @NotBlank(message = "message cannot be empty")
        String message,
        Boolean webSearch
) {
    public String normalizedConversationId() {
        if (conversationId == null || conversationId.isBlank()) {
            return "default";
        }

        return conversationId;
    }

    public String normalizedMode() { return "rag"; }

    public boolean webSearchRequested() {
        return Boolean.TRUE.equals(webSearch);
    }

    public WorkbenchChatRequest(String conversationId, String mode, String workspaceId, String message) {
        this(conversationId, mode, workspaceId, message, null);
    }

    public WorkbenchChatRequest(String conversationId, String mode, String message) {
        this(conversationId, mode, null, message, null);
    }
}

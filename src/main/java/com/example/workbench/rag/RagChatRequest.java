package com.example.workbench.rag;

import jakarta.validation.constraints.NotBlank;

/**
 * 问答请求。
 *
 * @param webSearch 用户是否显式要求联网搜索（界面「联网搜索」开关）。显式要求时跳过本地知识库，
 *                  直接走联网检索，不再依赖对问题时效性的猜测。
 */
public record RagChatRequest(
        String conversationId,
        String workspaceId,
        String clientConversationId,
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

    public String normalizedClientConversationId() {
        if (clientConversationId != null && !clientConversationId.isBlank()) {
            return clientConversationId.strip();
        }
        return normalizedConversationId();
    }

    /** 用户是否显式打开联网搜索；null 视为未要求。 */
    public boolean webSearchRequested() {
        return Boolean.TRUE.equals(webSearch);
    }

    public RagChatRequest(String conversationId, String workspaceId, String clientConversationId, String message) {
        this(conversationId, workspaceId, clientConversationId, message, null);
    }

    public RagChatRequest(String conversationId, String message) {
        this(conversationId, null, null, message, null);
    }

    public RagChatRequest(String conversationId, String workspaceId, String message) {
        this(conversationId, workspaceId, null, message, null);
    }
}

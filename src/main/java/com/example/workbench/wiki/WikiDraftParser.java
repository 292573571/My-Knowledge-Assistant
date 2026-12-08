package com.example.workbench.wiki;

import com.fasterxml.jackson.databind.ObjectMapper;

/**
 * AI 沉淀任务的模型输出解析：剥离 Markdown 代码块包裹、截取 JSON 主体、校验必填字段。
 *
 * <p>文档沉淀、问答回填、批量沉淀共用同一套解析规则，避免三处各自实现后对
 * 「模型带 ```json 包裹」「前后多一段解释文字」这类常见偏差的容忍度不一致。
 */
final class WikiDraftParser {

    private WikiDraftParser() {
    }

    /** 解析出的一篇知识页草稿。 */
    record Draft(String title, String contentMd) {
    }

    /**
     * 把模型原始输出解析成草稿。
     *
     * @throws IllegalStateException JSON 无法解析或缺少标题/正文
     */
    static Draft parse(ObjectMapper objectMapper, String output) {
        Draft draft;
        try {
            draft = objectMapper.readValue(cleanJson(output), Draft.class);
        } catch (com.fasterxml.jackson.core.JsonProcessingException exception) {
            throw new IllegalStateException("模型返回的 JSON 无法解析", exception);
        }
        if (draft == null || draft.title() == null || draft.title().isBlank()
                || draft.contentMd() == null || draft.contentMd().isBlank()) {
            throw new IllegalStateException("模型返回内容不完整");
        }
        return draft;
    }

    /** 去掉 ``` 包裹与 JSON 前后的解释文字，只留最外层花括号内容。 */
    static String cleanJson(String output) {
        if (output == null) return "";
        String cleaned = output.trim();
        if (cleaned.startsWith("```json")) {
            cleaned = cleaned.substring("```json".length()).trim();
        } else if (cleaned.startsWith("```")) {
            cleaned = cleaned.substring("```".length()).trim();
        }
        if (cleaned.endsWith("```")) {
            cleaned = cleaned.substring(0, cleaned.length() - "```".length()).trim();
        }
        int start = cleaned.indexOf('{');
        int end = cleaned.lastIndexOf('}');
        return start >= 0 && end > start ? cleaned.substring(start, end + 1) : cleaned;
    }
}

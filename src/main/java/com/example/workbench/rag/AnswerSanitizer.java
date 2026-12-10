package com.example.workbench.rag;

import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 模型输出清洗：清除误输出的内部提示语、问题回显、Unicode 损坏占位符，并统一列表编号。
 *
 * <p>从 {@link RagService} 抽出的无状态纯函数，不持有任何实例字段，便于单测与复用。
 * 行为与原先 RagService 内实现完全一致，仅做物理拆分。</p>
 */
final class AnswerSanitizer {

    private static final Pattern FALLBACK_PROMPT_LEAK_LINE = Pattern.compile(
            "(?m)^\\s*(?:来源标记[:：].*|对于不确定、时效性强或需要核实的事实.*)\\R?");

    private static final Map<String, String> CHINESE_NUMBERS = Map.of(
            "一", "1", "二", "2", "三", "3", "四", "4", "五", "5",
            "六", "6", "七", "7", "八", "8", "九", "9", "十", "10");

    private static final Pattern LIST_NUMBER_LINE = Pattern.compile("^([一二三四五六七八九十]|\\d+)[、.)]?\\s*(\\S.*)$");

    private AnswerSanitizer() {
    }

    /** 清除模型误输出的内部提示语和 Unicode 损坏占位符，避免污染页面与持久化会话。 */
    static String sanitize(String answer) {
        return sanitize(answer, null);
    }

    /** 在 {@link #sanitize(String)} 基础上，额外清除以“用户问题”形式回显的前缀。 */
    static String sanitize(String answer, String question) {
        if (answer == null || answer.isBlank()) {
            return answer == null ? "" : answer;
        }
        String sanitized = ModelOutputSanitizer.complete(
                FALLBACK_PROMPT_LEAK_LINE.matcher(answer.replace("\uFFFD", "")).replaceAll(""));
        if (question != null && !question.isBlank()) {
            Pattern promptEcho = Pattern.compile("(?is)^\\s*\\d+\\s*\\R\\s*user\\s*\\R\\s*"
                    + Pattern.quote(question.strip()) + "\\s*\\R?");
            sanitized = promptEcho.matcher(sanitized).replaceFirst("");
        }
        sanitized = normalizeFormatting(sanitized);
        return sanitized.strip();
    }

    /** 统一列表编号为阿拉伯数字、去掉重复括号。 */
    private static String normalizeFormatting(String answer) {
        String normalized = answer.replace("（（", "（").replace("））", "）")
                .replace("((", "(").replace("))", ")");
        StringBuilder result = new StringBuilder();
        for (String line : normalized.split("\\R", -1)) {
            String trimmed = line.stripLeading();
            Matcher matcher = LIST_NUMBER_LINE.matcher(trimmed);
            if (matcher.matches()) {
                String number = CHINESE_NUMBERS.getOrDefault(matcher.group(1), matcher.group(1));
                line = line.substring(0, line.length() - trimmed.length()) + number + ". " + matcher.group(2);
            }
            result.append(line).append('\n');
        }
        return result.toString().stripTrailing();
    }
}

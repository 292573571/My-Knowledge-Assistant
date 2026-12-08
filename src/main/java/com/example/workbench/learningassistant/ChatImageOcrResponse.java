package com.example.workbench.learningassistant;

/**
 * 聊天截图 OCR 结果。{@code truncated=true} 表示识别文本超过上限，前端应提示用户内容已截断。
 */
public record ChatImageOcrResponse(String text, int characters, boolean truncated) {
}

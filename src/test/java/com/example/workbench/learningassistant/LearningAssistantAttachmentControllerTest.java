package com.example.workbench.learningassistant;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

/**
 * 锁定 OCR 端点的真实路径。
 *
 * <p>回归背景：该端点一度写在 {@link LearningAssistantController} 里，而那个控制器有类级前缀
 * {@code /api/learning-assistant/sessions}，于是真实路径变成 {@code /sessions/attachments/ocr}；
 * 前端调用 {@code /api/learning-assistant/attachments/ocr} 时先被 AuthFilter 放行、随后 404，
 * 用户侧表现就是「截图识别失败」。standalone MockMvc 不走过滤器，正好能把路径问题暴露出来。</p>
 */
class LearningAssistantAttachmentControllerTest {

    private final ChatImageOcrService service = mock(ChatImageOcrService.class);
    private final MockMvc mockMvc = MockMvcBuilders
            .standaloneSetup(new LearningAssistantAttachmentController(service))
            .build();

    @Test
    @DisplayName("OCR 端点挂在文档约定的 /api/learning-assistant/attachments/ocr")
    void ocrEndpointMappedAtDocumentedPath() throws Exception {
        when(service.recognize(any())).thenReturn(new ChatImageOcrResponse("分布式事务两阶段提交", 10, false));

        mockMvc.perform(multipart("/api/learning-assistant/attachments/ocr")
                        .file(new MockMultipartFile("file", "shot.png", "image/png", new byte[] {1, 2, 3})))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.text").value("分布式事务两阶段提交"))
                .andExpect(jsonPath("$.characters").value(10))
                .andExpect(jsonPath("$.truncated").value(false));
    }

    @Test
    @DisplayName("旧的错误路径（挂在 sessions 下）不再存在")
    void legacySessionScopedPathIsGone() throws Exception {
        mockMvc.perform(multipart("/api/learning-assistant/sessions/attachments/ocr")
                        .file(new MockMultipartFile("file", "shot.png", "image/png", new byte[] {1, 2, 3})))
                .andExpect(status().isNotFound());
    }
}

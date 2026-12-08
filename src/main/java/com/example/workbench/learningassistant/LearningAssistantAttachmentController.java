package com.example.workbench.learningassistant;

import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestPart;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * 聊天附件的独立端点。
 *
 * <p>OCR 属于「会话无关」的能力：截图在建立会话之前就可能被识别，因此不挂在
 * {@code /api/learning-assistant/sessions} 下。此前该端点误写在会话控制器里，实际路径变成
 * {@code /api/learning-assistant/sessions/attachments/ocr}，前端按
 * {@code /api/learning-assistant/attachments/ocr} 调用时会被鉴权过滤器放行后 404，
 * 表现为「截图识别失败」。单独立类后路径与前端、README 一致，也便于用 standalone MockMvc 锁定路径。</p>
 */
@RestController
@RequestMapping("/api/learning-assistant")
public class LearningAssistantAttachmentController {

    private final ChatImageOcrService chatImageOcrService;

    public LearningAssistantAttachmentController(ChatImageOcrService chatImageOcrService) {
        this.chatImageOcrService = chatImageOcrService;
    }

    /**
     * 截图 OCR：把图片转成文本供聊天使用。鉴权由 AuthFilter 统一负责（路径以 /api/ 开头），
     * 图片大小、格式与像素上限在 service 与 ImageDocumentParser 中校验。
     */
    @PostMapping(path = "/attachments/ocr", consumes = MediaType.MULTIPART_FORM_DATA_VALUE)
    public ChatImageOcrResponse ocrAttachment(@RequestPart("file") MultipartFile file) {
        if (chatImageOcrService == null) {
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "图片识别服务暂不可用");
        }
        return chatImageOcrService.recognize(file);
    }
}

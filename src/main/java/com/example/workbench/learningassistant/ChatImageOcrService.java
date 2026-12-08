package com.example.workbench.learningassistant;

import com.example.workbench.rag.ImageDocumentParser;
import com.example.workbench.rag.ParsedDocument;
import java.io.IOException;
import java.util.Locale;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.multipart.MultipartFile;
import org.springframework.web.server.ResponseStatusException;

/**
 * 聊天截图 OCR：复用文档解析链路的图片校验（PNG/JPEG magic bytes、4000 万像素上限）
 * 与本机 Tesseract（chi_sim + eng），把截图转成文本后随消息送入现有 RAG 链路。
 *
 * <p>这样不需要给对话模型增加视觉能力，当前 DeepSeek 文本模型也能回答截图里的报错、
 * 代码和表单内容；图表与复杂 UI 版式不在 OCR 能力范围内，会在前端提示用户改用文字描述。</p>
 */
@Service
public class ChatImageOcrService {

    private final ImageDocumentParser imageDocumentParser;
    private final long maxBytes;
    private final int maxChars;

    public ChatImageOcrService(
            ImageDocumentParser imageDocumentParser,
            @Value("${workbench.chat.ocr.max-bytes:10485760}") long maxBytes,
            @Value("${workbench.chat.ocr.max-chars:8000}") int maxChars
    ) {
        this.imageDocumentParser = imageDocumentParser;
        this.maxBytes = Math.max(1024, maxBytes);
        this.maxChars = Math.max(100, maxChars);
    }

    public ChatImageOcrResponse recognize(MultipartFile file) {
        if (file == null || file.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "请选择要识别的图片");
        }
        if (file.getSize() > maxBytes) {
            throw new ResponseStatusException(HttpStatus.PAYLOAD_TOO_LARGE,
                    "图片不能超过 " + (maxBytes / 1024 / 1024) + "MB，请压缩后再试");
        }
        String name = file.getOriginalFilename() == null ? "" : file.getOriginalFilename().toLowerCase(Locale.ROOT);
        if (!name.endsWith(".png") && !name.endsWith(".jpg") && !name.endsWith(".jpeg")) {
            throw new ResponseStatusException(HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "仅支持 PNG、JPG、JPEG 截图");
        }
        byte[] content;
        try {
            content = file.getBytes();
        } catch (IOException exception) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "图片读取失败，请重新上传", exception);
        }
        ParsedDocument document;
        try {
            document = imageDocumentParser.parse(content);
        } catch (IllegalArgumentException exception) {
            // 解析器在「未识别到文字」和「图片损坏」时都抛 IllegalArgumentException，分别给出不同建议。
            String reason = exception.getMessage() == null ? "" : exception.getMessage();
            if (reason.contains("未识别到")) {
                throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                        "图片中没有识别到文字，请截取更清晰的内容，或直接描述问题", exception);
            }
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, reason.isBlank() ? "图片无法解析" : reason, exception);
        }
        String text = normalize(document.content());
        if (text.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "图片中没有识别到文字，请截取更清晰的内容，或直接描述问题");
        }
        boolean truncated = text.length() > maxChars;
        if (truncated) {
            text = text.substring(0, maxChars).stripTrailing();
        }
        return new ChatImageOcrResponse(text, text.length(), truncated);
    }

    private String normalize(String content) {
        if (content == null) return "";
        // 保留换行（代码截图依赖缩进结构），但压缩连续空行，避免 OCR 噪声浪费上下文。
        return content.replace("\r\n", "\n")
                .replace('\r', '\n')
                .replaceAll("\n{3,}", "\n\n")
                .strip();
    }
}

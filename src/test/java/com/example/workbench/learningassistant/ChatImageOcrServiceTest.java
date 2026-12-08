package com.example.workbench.learningassistant;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.workbench.rag.ImageDocumentParser;
import com.example.workbench.rag.ParsedDocument;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.web.server.ResponseStatusException;

class ChatImageOcrServiceTest {

    private final ImageDocumentParser parser = mock(ImageDocumentParser.class);
    private final ChatImageOcrService service = new ChatImageOcrService(parser, 1024, 100);

    @Test
    void returnsRecognizedText() {
        when(parser.parse(any(byte[].class))).thenReturn(document("报错信息：连接超时"));

        ChatImageOcrResponse response = service.recognize(image("screenshot.png", 10));

        assertEquals("报错信息：连接超时", response.text());
        assertEquals(9, response.characters());
        assertTrue(!response.truncated());
    }

    @Test
    void truncatesLongOcrText() {
        when(parser.parse(any(byte[].class))).thenReturn(document("字".repeat(200)));

        ChatImageOcrResponse response = service.recognize(image("screenshot.png", 10));

        assertEquals(100, response.characters());
        assertTrue(response.truncated());
    }

    @Test
    void rejectsWhenNoTextRecognized() {
        when(parser.parse(any(byte[].class))).thenThrow(new IllegalArgumentException("图片未识别到可索引文字"));

        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> service.recognize(image("screenshot.png", 10)));

        assertEquals(HttpStatus.UNPROCESSABLE_ENTITY, exception.getStatusCode());
    }

    @Test
    void rejectsOversizedFile() {
        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> service.recognize(image("screenshot.png", 4096)));

        assertEquals(HttpStatus.PAYLOAD_TOO_LARGE, exception.getStatusCode());
    }

    @Test
    void rejectsUnsupportedFormat() {
        ResponseStatusException exception = assertThrows(ResponseStatusException.class,
                () -> service.recognize(image("screenshot.webp", 10)));

        assertEquals(HttpStatus.UNSUPPORTED_MEDIA_TYPE, exception.getStatusCode());
    }

    private MockMultipartFile image(String name, int size) {
        return new MockMultipartFile("file", name, "image/png", new byte[size]);
    }

    private ParsedDocument document(String content) {
        return new ParsedDocument("image", content, null, List.of());
    }
}

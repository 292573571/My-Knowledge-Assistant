package com.example.workbench.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.workbench.auth.AppUser;
import com.example.workbench.workspace.WorkspaceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class WikiDraftTaskServiceTest {

    private ChatClient chatClient;
    private WikiDraftTaskService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        WorkspaceService workspaceService = mock(WorkspaceService.class);
        chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        ObjectProvider<ChatClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(chatClient);
        TaskExecutor syncExecutor = Runnable::run;
        service = new WikiDraftTaskService(mock(jakarta.persistence.EntityManager.class),
                workspaceService, provider, new ObjectMapper(), syncExecutor);
    }

    private AppUser user(long id) {
        AppUser user = new AppUser("user-" + id, "用户" + id, "hash");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private String draftJson(String title, String content) {
        return "{\"title\":\"" + title + "\",\"contentMd\":\"" + content + "\"}";
    }

    /** 用链式 mock 捕获传给 user() 的 prompt，避开 ChatClient 内部类型。 */
    private void stubContent(String content) {
        when(chatClient.prompt().user(anyString()).call().content()).thenReturn(content);
    }

    private String capturedPrompt() {
        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        // stub 时的 anyString() 与真实调用都会命中，取最后一次真实调用的 prompt
        org.mockito.Mockito.verify(chatClient.prompt(), org.mockito.Mockito.atLeastOnce()).user(promptCaptor.capture());
        return promptCaptor.getValue();
    }

    @Test
    void submitFromChatGeneratesDraftWithChatPrompt() {
        stubContent(draftJson("向量检索", "## 摘要\\n内容"));

        String taskId = service.submitFromChat(user(1L), "ws-1", "什么是 pgvector？",
                "pgvector 是向量数据库扩展", List.of("db-guide.md"));

        WikiDraftTaskService.DraftTaskView view = service.poll(user(1L), taskId);
        assertThat(view.status()).isEqualTo("SUCCEEDED");
        assertThat(view.title()).isEqualTo("向量检索");
        assertThat(view.contentMd()).contains("摘要");

        String prompt = capturedPrompt();
        assertThat(prompt).contains("什么是 pgvector？");
        assertThat(prompt).contains("pgvector 是向量数据库扩展");
        assertThat(prompt).contains("db-guide.md");
        assertThat(prompt).contains(WikiSchemaRules.INGEST);
    }

    @Test
    void submitFromChatForbidsUnvalidatedModelSupplementAsFact() {
        stubContent(draftJson("结论", "## 核心要点\\n- 事实（未验证）"));
        service.submitFromChat(user(1L), "ws-1", "问", "答", List.of());
        String prompt = capturedPrompt();
        assertThat(prompt).contains("未验证");
        assertThat(prompt).contains("无本地资料来源");
    }

    @Test
    void submitFromChatRejectsBlankAnswer() {
        assertThatThrownBy(() -> service.submitFromChat(user(1L), "ws-1", "问", "  ", null))
                .isInstanceOf(ResponseStatusException.class)
                .extracting(e -> ((ResponseStatusException) e).getStatusCode())
                .isEqualTo(HttpStatus.BAD_REQUEST);
    }

    @Test
    void submitFromChatMarksFailedWhenModelReturnsBadJson() {
        stubContent("not json");
        String taskId = service.submitFromChat(user(1L), "ws-1", "问", "答", null);
        WikiDraftTaskService.DraftTaskView view = service.poll(user(1L), taskId);
        assertThat(view.status()).isEqualTo("FAILED");
        assertThat(view.error()).contains("IllegalStateException");
    }

    @Test
    void pollRejectsOtherUser() {
        stubContent(draftJson("标题", "内容"));
        String taskId = service.submitFromChat(user(1L), "ws-1", "问", "答", null);
        assertThat(service.poll(user(2L), taskId)).isNull();
    }
}

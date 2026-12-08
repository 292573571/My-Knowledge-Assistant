package com.example.workbench.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.workbench.auth.AppUser;
import com.example.workbench.rag.DocumentIndexEntry;
import com.example.workbench.rag.DocumentIngestionService;
import com.example.workbench.workspace.WorkspaceAccessContext;
import com.example.workbench.workspace.WorkspaceRole;
import com.example.workbench.workspace.WorkspaceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.web.server.ResponseStatusException;

class WikiBatchIngestServiceTest {

    private ChatClient chatClient;
    private WikiDraftTaskService draftTaskService;
    private WikiPageService wikiPageService;
    private WikiPageRepository pageRepository;
    private DocumentIngestionService ingestionService;
    private WorkspaceService workspaceService;
    private WikiBatchIngestService service;

    private final WorkspaceAccessContext access =
            new WorkspaceAccessContext("7", "personal-7", WorkspaceRole.OWNER);

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        draftTaskService = mock(WikiDraftTaskService.class);
        wikiPageService = mock(WikiPageService.class);
        pageRepository = mock(WikiPageRepository.class);
        ingestionService = mock(DocumentIngestionService.class);
        workspaceService = mock(WorkspaceService.class);
        chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        ObjectProvider<ChatClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(chatClient);
        when(workspaceService.access(any(), anyString())).thenReturn(access);
        when(draftTaskService.loadDocumentContext(any(), anyString(), anyString())).thenReturn("文档正文内容");
        when(wikiPageService.list(anyString())).thenReturn(List.of());

        TaskExecutor syncExecutor = Runnable::run;
        service = new WikiBatchIngestService(draftTaskService, wikiPageService, pageRepository,
                ingestionService, workspaceService, provider, new ObjectMapper(), syncExecutor);
    }

    private AppUser user(long id) {
        AppUser user = new AppUser("user-" + id, "用户" + id, "hash");
        ReflectionTestUtils.setField(user, "id", id);
        return user;
    }

    private DocumentIndexEntry entry(String documentId, String fileName, String category) {
        return new DocumentIndexEntry(documentId, fileName, "docs/" + fileName, "hash", 3, Instant.now(),
                category, "INDEXED", "7");
    }

    private String draftJson(String title) {
        return "{\"title\":\"" + title + "\",\"contentMd\":\"## 摘要\\n正文\"}";
    }

    /** 按调用顺序依次返回模型输出；调用次数超过给定值时，后续沿用最后一个值。 */
    private void stubModelOutputs(String... outputs) {
        when(chatClient.prompt().user(anyString()).call().content())
                .thenReturn(outputs[0], java.util.Arrays.copyOfRange(outputs, 1, outputs.length));
    }

    private WikiBatchIngestService.View awaitView(AppUser user, String taskId) {
        return service.poll(user, taskId);
    }

    @Test
    void ingestsAllDocumentsAndLinksPlannedTitles() {
        when(ingestionService.listWorkspaceIndexedDocuments(access)).thenReturn(List.of(
                entry("doc-1", "数据库规范.pdf", "SOURCE"),
                entry("doc-2", "发布流程.md", "SOURCE")));
        stubModelOutputs(
                "{\"titles\":[{\"documentId\":\"doc-1\",\"title\":\"数据库规范\"},"
                        + "{\"documentId\":\"doc-2\",\"title\":\"发布流程\"}]}",
                draftJson("数据库规范"),
                draftJson("发布流程"));
        when(wikiPageService.create(any(), eq("personal-7"), any()))
                .thenReturn(dto("p1", "数据库规范"), dto("p2", "发布流程"));

        String taskId = service.submit(user(7), "personal-7", null, false, 10);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.status()).isEqualTo("SUCCEEDED");
        assertThat(view.total()).isEqualTo(2);
        assertThat(view.succeeded()).isEqualTo(2);
        assertThat(view.failed()).isZero();
        assertThat(view.items()).extracting(WikiBatchIngestService.Item::status)
                .containsOnly("SUCCEEDED");

        ArgumentCaptor<String> promptCaptor = ArgumentCaptor.forClass(String.class);
        verify(chatClient.prompt(), org.mockito.Mockito.atLeastOnce()).user(promptCaptor.capture());
        String bodyPrompt = promptCaptor.getAllValues().stream()
                .filter(prompt -> prompt.contains("沉淀成一篇 wiki 知识页"))
                .findFirst()
                .orElseThrow();
        // 规划出的另一篇标题应出现在互链候选里
        assertThat(bodyPrompt).contains("发布流程");
        assertThat(bodyPrompt).contains("[[页面名]]");
    }

    @Test
    void skipsAlreadyIngestedDocumentWithoutOverwrite() {
        when(ingestionService.listWorkspaceIndexedDocuments(access))
                .thenReturn(List.of(entry("doc-1", "数据库规范.pdf", "SOURCE")));
        when(pageRepository.findFirstByWorkspaceIdAndSourceTypeAndSourceRefOrderByUpdatedAtDesc(
                "personal-7", "DOCUMENT", "doc-1"))
                .thenReturn(Optional.of(entity("p1", "数据库规范", "doc-1")));

        String taskId = service.submit(user(7), "personal-7", null, false, 10);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.skipped()).isEqualTo(1);
        assertThat(view.items().get(0).status()).isEqualTo("SKIPPED");
        assertThat(view.items().get(0).pageId()).isEqualTo("p1");
        verify(wikiPageService, never()).create(any(), anyString(), any());
        verify(wikiPageService, never()).update(any(), anyString(), anyString(), any());
    }

    @Test
    void overwritesAlreadyIngestedDocumentWhenRequested() {
        when(ingestionService.listWorkspaceIndexedDocuments(access))
                .thenReturn(List.of(entry("doc-1", "数据库规范.pdf", "SOURCE")));
        when(pageRepository.findFirstByWorkspaceIdAndSourceTypeAndSourceRefOrderByUpdatedAtDesc(
                "personal-7", "DOCUMENT", "doc-1"))
                .thenReturn(Optional.of(entity("p1", "旧标题", "doc-1")));
        stubModelOutputs(draftJson("数据库规范"));
        when(wikiPageService.update(any(), eq("personal-7"), eq("p1"), any()))
                .thenReturn(dto("p1", "数据库规范"));

        String taskId = service.submit(user(7), "personal-7", null, true, 10);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.succeeded()).isEqualTo(1);
        verify(wikiPageService).update(any(), eq("personal-7"), eq("p1"), any());
        verify(wikiPageService, never()).create(any(), anyString(), any());
    }

    @Test
    void oneFailureDoesNotStopTheRest() {
        when(ingestionService.listWorkspaceIndexedDocuments(access)).thenReturn(List.of(
                entry("doc-1", "坏文档.pdf", "SOURCE"),
                entry("doc-2", "好文档.md", "SOURCE")));
        when(draftTaskService.loadDocumentContext(any(), anyString(), eq("doc-1"))).thenReturn("");
        when(draftTaskService.loadDocumentContext(any(), anyString(), eq("doc-2"))).thenReturn("正文");
        stubModelOutputs(draftJson("好文档"));
        when(wikiPageService.create(any(), eq("personal-7"), any())).thenReturn(dto("p2", "好文档"));

        String taskId = service.submit(user(7), "personal-7", null, false, 10);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.status()).isEqualTo("SUCCEEDED");
        assertThat(view.failed()).isEqualTo(1);
        assertThat(view.succeeded()).isEqualTo(1);
        assertThat(view.items()).extracting(WikiBatchIngestService.Item::documentId)
                .containsExactly("doc-1", "doc-2");
    }

    @Test
    void rejectsWhenNoChatClientAvailable() {
        ObjectProvider<ChatClient> emptyProvider = mock(ObjectProvider.class);
        WikiBatchIngestService withoutModel = new WikiBatchIngestService(draftTaskService, wikiPageService,
                pageRepository, ingestionService, workspaceService, emptyProvider, new ObjectMapper(), Runnable::run);

        assertThatThrownBy(() -> withoutModel.submit(user(7), "personal-7", null, false, 10))
                .isInstanceOf(ResponseStatusException.class)
                .satisfies(exception -> assertThat(((ResponseStatusException) exception).getStatusCode())
                        .isEqualTo(HttpStatus.SERVICE_UNAVAILABLE));
    }

    @Test
    void limitsDocumentsToRequestedLimit() {
        when(ingestionService.listWorkspaceIndexedDocuments(access)).thenReturn(List.of(
                entry("doc-1", "a.md", "SOURCE"),
                entry("doc-2", "b.md", "SOURCE"),
                entry("doc-3", "c.md", "SOURCE")));
        stubModelOutputs(draftJson("A"));
        when(wikiPageService.create(any(), eq("personal-7"), any())).thenReturn(dto("p1", "A"));

        String taskId = service.submit(user(7), "personal-7", null, false, 1);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.total()).isEqualTo(1);
        assertThat(view.succeeded()).isEqualTo(1);
    }

    @Test
    void excludesWikiPagesFromCandidates() {
        when(ingestionService.listWorkspaceIndexedDocuments(access)).thenReturn(List.of(
                entry("wiki-1", "已有页面.md", "WIKI_PAGE")));

        String taskId = service.submit(user(7), "personal-7", null, false, 10);

        WikiBatchIngestService.View view = awaitView(user(7), taskId);
        assertThat(view.total()).isZero();
        assertThat(view.status()).isEqualTo("SUCCEEDED");
    }

    private WikiPageEntity entity(String id, String title, String documentId) {
        WikiPageEntity entity = new WikiPageEntity(id, "personal-7", null, title, id,
                "旧正文", "7", Instant.now(), Instant.now());
        entity.setSourceType("DOCUMENT");
        entity.setSourceRef(documentId);
        return entity;
    }

    private WikiPageDto dto(String id, String title) {
        Instant now = Instant.now();
        return new WikiPageDto(id, "personal-7", null, title, id, "正文", "7", now, now, "DOCUMENT", "doc");
    }
}

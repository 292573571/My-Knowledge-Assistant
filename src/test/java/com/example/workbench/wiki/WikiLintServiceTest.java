package com.example.workbench.wiki;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import com.example.workbench.kg.KnowledgeGraphService;
import jakarta.persistence.EntityManager;
import jakarta.persistence.Query;
import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.beans.factory.ObjectProvider;

class WikiLintServiceTest {

    private WikiPageRepository pageRepository;
    private KnowledgeGraphService graphService;
    private EntityManager entityManager;
    private ChatClient chatClient;
    private WikiLintService service;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        pageRepository = mock(WikiPageRepository.class);
        graphService = mock(KnowledgeGraphService.class);
        entityManager = mock(EntityManager.class);
        chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
        ObjectProvider<ChatClient> provider = mock(ObjectProvider.class);
        when(provider.getIfAvailable()).thenReturn(chatClient);
        // 默认无矛盾：LLM 返回空
        when(chatClient.prompt().user(anyString()).call().content()).thenReturn("");
        service = new WikiLintService(pageRepository, graphService, entityManager, provider);
    }

    private WikiPageEntity page(String id, String title, String content) {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        return new WikiPageEntity(id, "ws-1", null, title, title, content, "owner-1", now, now);
    }

    @Test
    void detectsBrokenWikiLink() {
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of(
                page("p1", "向量检索", "见 [[不存在的页面]] 与 [[向量检索]]")));

        WikiLintService.LintReport report = service.lint("ws-1");

        assertThat(report.issues()).extracting(WikiLintService.Issue::type).contains("断链");
        assertThat(report.issues()).filteredOn(i -> "断链".equals(i.type()))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.detail()).contains("不存在的页面");
                    assertThat(issue.pageId()).isEqualTo("p1");
                });
        // 自链接（[[向量检索]]）不算断链
        assertThat(report.counts().get("断链")).isEqualTo(1);
    }

    @Test
    void detectsOrphanPageWhenNoNeighborsAndNoParent() {
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of(
                page("p1", "孤立页", "没有任何链接"),
                page("p2", "有父页", "内容")));
        WikiPageEntity child = page("p2", "有父页", "内容");
        child.setParentId("p1");
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of(
                page("p1", "孤立页", "没有任何链接"), child));
        when(graphService.neighborWikiPageIds("ws-1", "p1")).thenReturn(Set.of());
        when(graphService.neighborWikiPageIds("ws-1", "p2")).thenReturn(Set.of("p1"));

        WikiLintService.LintReport report = service.lint("ws-1");

        assertThat(report.issues()).filteredOn(i -> "孤立页".equals(i.type()))
                .extracting(WikiLintService.Issue::pageId).containsExactly("p1");
    }

    @Test
    void detectsStalePageWhenSourceIngestedAfterNoteUpdate() {
        WikiPageEntity note = page("p1", "DB 规范笔记", "内容");
        note.setSourceType("DOCUMENT");
        note.setSourceRef("doc-1");
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of(note));

        Query query = mock(Query.class, org.mockito.Mockito.RETURNS_SELF);
        java.sql.Timestamp fresh = java.sql.Timestamp.from(Instant.parse("2026-06-01T00:00:00Z"));
        org.mockito.Mockito.doReturn(query).when(entityManager).createNativeQuery(anyString());
        org.mockito.Mockito.doReturn(java.util.Collections.singletonList((Object) new Object[]{"db-guide.md", fresh})).when(query).getResultList();

        WikiLintService.LintReport report = service.lint("ws-1");

        assertThat(report.issues()).filteredOn(i -> "待核实".equals(i.type()))
                .singleElement().satisfies(issue -> assertThat(issue.detail()).contains("db-guide.md"));
    }

    @Test
    void reportsLlmUnavailableWhenNoChatClient() {
        ObjectProvider<ChatClient> empty = mock(ObjectProvider.class);
        when(empty.getIfAvailable()).thenReturn(null);
        WikiLintService noLlm = new WikiLintService(pageRepository, graphService, entityManager, empty);
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of());

        WikiLintService.LintReport report = noLlm.lint("ws-1");

        assertThat(report.llmAvailable()).isFalse();
        assertThat(report.issues()).isEmpty();
    }

    @Test
    void parsesContradictionFromLlmOutput() {
        when(pageRepository.findByWorkspaceIdOrderByTitleAsc("ws-1")).thenReturn(List.of(
                page("p1", "方案A", "结论：用 REST"),
                page("p2", "方案B", "结论：用 GraphQL")));
        when(chatClient.prompt().user(anyString()).call().content())
                .thenReturn("方案A|方案B|一个说用 REST，一个说用 GraphQL");

        WikiLintService.LintReport report = service.lint("ws-1");

        assertThat(report.issues()).filteredOn(i -> "矛盾".equals(i.type()))
                .singleElement().satisfies(issue -> {
                    assertThat(issue.pageId()).isEqualTo("p1");
                    assertThat(issue.relatedPageId()).isEqualTo("p2");
                    assertThat(issue.detail()).contains("REST");
                });
    }
}

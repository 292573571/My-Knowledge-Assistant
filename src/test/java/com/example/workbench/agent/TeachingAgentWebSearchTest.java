package com.example.workbench.agent;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.RETURNS_DEEP_STUBS;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.example.workbench.auth.AppUser;
import com.example.workbench.conversation.ConversationContextStore;
import com.example.workbench.learning.LearningRecordService;
import com.example.workbench.memory.ChatMessage;
import com.example.workbench.modelconfig.ModelClientFactory;
import com.example.workbench.modelconfig.ModelConfigContext;
import com.example.workbench.modelconfig.ModelConfigService;
import com.example.workbench.modelconfig.ModelSpec;
import com.example.workbench.tools.SearchFreshness;
import com.example.workbench.tools.WebSearchResult;
import com.example.workbench.tools.WebSearchService;
import com.example.workbench.workspace.WorkspaceAccessContext;
import com.example.workbench.workspace.WorkspaceRole;
import com.example.workbench.workspace.WorkspaceService;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import reactor.core.publisher.Flux;

/** 教学模式联网：时效问题自动搜网并以不可信块注入 prompt，本地问题不受影响。 */
class TeachingAgentWebSearchTest {

    private final ChatClient chatClient = mock(ChatClient.class, RETURNS_DEEP_STUBS);
    private final TeachingReadOnlyService readOnlyService = mock(TeachingReadOnlyService.class);
    private final TeachingCheckService checkService = mock(TeachingCheckService.class);
    private final LearningRecordService learningRecordService = mock(LearningRecordService.class);
    private final WorkspaceService workspaceService = mock(WorkspaceService.class);
    private final ModelConfigContext modelConfigContext = mock(ModelConfigContext.class);
    private final ModelConfigService modelConfigService = mock(ModelConfigService.class);
    private final ModelClientFactory modelClientFactory = mock(ModelClientFactory.class);
    private final WebSearchService webSearchService = mock(WebSearchService.class);

    private final AppUser user = new AppUser("alice", "Alice", "hash");
    private final WorkspaceAccessContext access =
            new WorkspaceAccessContext("user-1", "workspace-a", WorkspaceRole.VIEWER);
    private final ModelSpec spec = new ModelSpec(
            "pool", "https://api.example.com", "key", "deepseek-teaching", 0.7, null, null, 1000L, null);

    private TeachingAgentService service() {
        TeachingAgentService service = new TeachingAgentService(chatClient, readOnlyService, checkService,
                learningRecordService, new ObjectMapper(), workspaceService,
                modelConfigContext, modelConfigService, modelClientFactory, null);
        service.setWebSearchService(webSearchService);
        return service;
    }

    private void stubStreamAndCheck() {
        when(modelConfigService.resolve(any())).thenReturn(spec);
        when(modelClientFactory.clientFor(spec)).thenReturn(chatClient);
        when(chatClient.prompt().system(anyString()).messages(anyList()).user(anyString())
                .tools(any(Object[].class)).stream().chatResponse())
                .thenReturn(Flux.just(new ChatResponse(List.of(new Generation(new AssistantMessage("讲解正文"))))));
        when(chatClient.prompt().system(anyString()).user(anyString()).call().chatResponse())
                .thenReturn(new ChatResponse(List.of(new Generation(
                        new AssistantMessage("{\"topic\":\"春兴精工\",\"checkQuestion\":\"近年来业务有何变化？\"}")))));
        when(checkService.createPending(any(), any(), anyString(), anyString(), anyString(), anyString()))
                .thenReturn(new TeachingCheckPrompt("check-1", "近年来业务有何变化？"));
    }

    @Test
    @DisplayName("时效性教学问题自动联网，结果以不可信块注入 prompt")
    void injectsWebResultsForFreshQuestion() {
        stubStreamAndCheck();
        when(webSearchService.search(anyString(), any())).thenReturn(List.of(
                new WebSearchResult("春兴精工最新公告", "https://example.com/cxjg", "近期公告摘要")));

        TeachingAgentResult result = service().streamChat(user, access,
                new TeachingAgentRequest("workspace-a", "lesson-1", "春兴精工", TeachingUserLevel.BEGINNER,
                        "春兴精工最近怎么样"),
                token -> { }, () -> false);

        assertThat(result.answer()).isEqualTo("讲解正文");
        verify(webSearchService, org.mockito.Mockito.atLeastOnce())
                .search(eq("春兴精工最近怎么样"), eq(SearchFreshness.WEEK));
        String webSection = service().webContext("春兴精工最近怎么样", "lesson-1");
        assertThat(webSection)
                .contains("<<<BEGIN_UNTRUSTED_WEB_RESULT>>>")
                .contains("春兴精工最新公告")
                .contains("不可信");
    }

    @Test
    @DisplayName("本地代码问题不触发联网")
    void localCodeQuestionDoesNotSearch() {
        stubStreamAndCheck();

        service().streamChat(user, access,
                new TeachingAgentRequest("workspace-a", "lesson-2", "Java", TeachingUserLevel.BEGINNER,
                        "请解释这段代码的作用"),
                token -> { }, () -> false);

        verify(webSearchService, never()).search(anyString(), any());
        assertThat(service().webContext("请解释这段代码的作用", "lesson-2")).isEmpty();
    }

    @Test
    @DisplayName("搜索无结果时静默降级，教学回答照常完成")
    void emptyResultsDegradeSilently() {
        stubStreamAndCheck();
        when(webSearchService.search(anyString(), any())).thenReturn(List.of());

        TeachingAgentResult result = service().streamChat(user, access,
                new TeachingAgentRequest("workspace-a", "lesson-3", "春兴精工", TeachingUserLevel.BEGINNER,
                        "春兴精工最近怎么样"),
                token -> { }, () -> false);

        assertThat(result.answer()).isEqualTo("讲解正文");
        assertThat(service().webContext("春兴精工最近怎么样", "lesson-3")).isEmpty();
    }

    @Test
    @DisplayName("纯追问借用上一轮时效问题联网，搜索词是历史问题而非「还有吗」")
    void followUpBorrowsPreviousFreshQuestion() {
        ConversationContextStore store = mock(ConversationContextStore.class);
        when(store.recent(any(), eq("workspace-a"), eq("lesson-4"), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(
                        new ChatMessage("user", "春兴精工最近怎么样"),
                        new ChatMessage("assistant", "好的，我来分析一下。")));
        TeachingAgentService withStore = new TeachingAgentService(chatClient, readOnlyService, checkService,
                learningRecordService, new ObjectMapper(), workspaceService,
                modelConfigContext, modelConfigService, modelClientFactory, store);
        withStore.setWebSearchService(webSearchService);
        when(webSearchService.search(anyString(), any())).thenReturn(List.of(
                new WebSearchResult("春兴精工最新公告", "https://example.com/cxjg", "近期公告摘要")));

        String webSection = withStore.webContext("还有吗", "lesson-4", user, "workspace-a");

        assertThat(webSection).contains("<<<BEGIN_UNTRUSTED_WEB_RESULT>>>").contains("春兴精工最新公告");
        verify(webSearchService).search(eq("春兴精工最近怎么样"), eq(SearchFreshness.WEEK));
    }

    @Test
    @DisplayName("追问但历史无时效问题时保持不联网")
    void followUpWithNoFreshHistoryDoesNotSearch() {
        ConversationContextStore store = mock(ConversationContextStore.class);
        when(store.recent(any(), eq("workspace-a"), eq("lesson-5"), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new ChatMessage("user", "这段代码怎么优化")));
        TeachingAgentService withStore = new TeachingAgentService(chatClient, readOnlyService, checkService,
                learningRecordService, new ObjectMapper(), workspaceService,
                modelConfigContext, modelConfigService, modelClientFactory, store);
        withStore.setWebSearchService(webSearchService);

        assertThat(withStore.webContext("还有吗", "lesson-5", user, "workspace-a")).isEmpty();
        verify(webSearchService, never()).search(anyString(), any());
    }

    @Test
    @DisplayName("复杂指代用模型改写成独立问题后联网搜索")
    void referentialQuestionRewrittenThenSearched() {
        ConversationContextStore store = mock(ConversationContextStore.class);
        when(store.recent(any(), eq("workspace-a"), eq("lesson-6"), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(
                        new ChatMessage("user", "帮我看看春兴精工"),
                        new ChatMessage("assistant", "春兴精工是一家精密制造企业。")));
        TeachingAgentService withStore = new TeachingAgentService(chatClient, readOnlyService, checkService,
                learningRecordService, new ObjectMapper(), workspaceService,
                modelConfigContext, modelConfigService, modelClientFactory, store);
        withStore.setWebSearchService(webSearchService);
        when(modelConfigService.resolve(any())).thenReturn(spec);
        when(modelClientFactory.clientFor(spec)).thenReturn(chatClient);
        // 指代改写调用：system + messages + user + call
        when(chatClient.prompt().system(anyString()).messages(anyList()).user(anyString())
                .call().chatResponse())
                .thenReturn(new ChatResponse(List.of(new Generation(
                        new AssistantMessage("RELATED: 春兴精工为什么上涨")))));
        when(webSearchService.search(anyString(), any())).thenReturn(List.of(
                new WebSearchResult("春兴精工上涨原因", "https://example.com/x", "原因摘要")));

        String webSection = withStore.webContext("它为什么涨", "lesson-6", user, "workspace-a");

        assertThat(webSection).contains("<<<BEGIN_UNTRUSTED_WEB_RESULT>>>").contains("春兴精工上涨原因");
        verify(webSearchService).search(eq("春兴精工为什么上涨"), any());
    }

    @Test
    @DisplayName("指代改写失败时静默不联网，不阻断教学")
    void rewriteFailureDegradesSilently() {
        ConversationContextStore store = mock(ConversationContextStore.class);
        when(store.recent(any(), eq("workspace-a"), eq("lesson-7"), org.mockito.ArgumentMatchers.anyInt()))
                .thenReturn(List.of(new ChatMessage("user", "帮我看看春兴精工")));
        TeachingAgentService withStore = new TeachingAgentService(chatClient, readOnlyService, checkService,
                learningRecordService, new ObjectMapper(), workspaceService,
                modelConfigContext, modelConfigService, modelClientFactory, store);
        withStore.setWebSearchService(webSearchService);
        when(modelConfigService.resolve(any())).thenReturn(spec);
        when(modelClientFactory.clientFor(spec)).thenReturn(chatClient);
        // 模型返回 INDEPENDENT（不依赖历史）或空 → 不改写，原句「它为什么涨」但仍含指代无实体
        when(chatClient.prompt().system(anyString()).messages(anyList()).user(anyString())
                .call().chatResponse())
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("INDEPENDENT")))));

        // 改写不出独立实体 → 放弃联网（拿无实体原句搜也搜不到），且不抛异常
        assertThat(withStore.webContext("它为什么涨", "lesson-7", user, "workspace-a")).isEmpty();
        verify(webSearchService, never()).search(anyString(), any());
    }
}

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
import com.example.workbench.learning.LearningRecordService;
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
}

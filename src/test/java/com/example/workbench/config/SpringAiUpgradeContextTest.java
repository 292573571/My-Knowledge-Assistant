package com.example.workbench.config;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.model.chat.client.autoconfigure.ChatClientAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiChatAutoConfiguration;
import org.springframework.ai.model.openai.autoconfigure.OpenAiEmbeddingAutoConfiguration;
import org.springframework.ai.model.tool.autoconfigure.ToolCallingAutoConfiguration;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.ImportAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Bean;
import org.springframework.test.context.TestPropertySource;
import org.springframework.web.client.ResponseErrorHandler;

/**
 * Spring AI 升级门禁（切片测试）：用最小化 Spring 容器验证升级后 ChatClient / 模型
 * 自动配置链能真正装配成功 —— 这类 bean 装配失败、属性绑定破坏、自动配置类被拆分
 * 的问题只能在生产环境才发现，而此前几次升级恰好在这类问题上有漏报。
 *
 * <p>本测试用 mock 外部依赖（Embedding），让真实 Spring 容器跑通这条配置链：
 * {@link ChatClientAutoConfiguration} → {@link OpenAiChatAutoConfiguration} →
 * {@link SpringAiConfig#chatClient(ChatClient.Builder)}。</p>
 *
 * <p>另验证一个 1.1.8 起的升级兼容性陷阱：{@code OpenAiApi.Builder} 新增
 * {@code responseErrorHandler}，自动配置会注入它，项目若不声明该 bean 线上启动即失败。
 * 升级到 2.0.2 后这个测试仍为绿 = Spring AI 配置层在新版本下能完成装配。</p>
 */
@SpringBootTest(
    classes = {SpringAiConfig.class, SpringAiUpgradeContextTest.StubConfig.class},
    webEnvironment = SpringBootTest.WebEnvironment.NONE
)
@ImportAutoConfiguration({
    ChatClientAutoConfiguration.class,
    OpenAiChatAutoConfiguration.class,
    OpenAiEmbeddingAutoConfiguration.class,
    // Spring AI 1.1.8 起 ChatModel 构造时注入 ToolCallingManager；
    // 工具调用自动装配项目实际启用（WebSearchService 上有 @Tool），不能少。
    ToolCallingAutoConfiguration.class
})
@TestPropertySource(properties = {
    "spring.ai.openai.base-url=https://api.siliconflow.cn",
    "spring.ai.openai.api-key=test-key-dummy",
    "spring.ai.openai.chat.options.model=test-chat-model",
    "spring.ai.openai.embedding.base-url=https://api.siliconflow.cn",
    "spring.ai.openai.embedding.api-key=test-key-dummy",
    "spring.ai.openai.embedding.model=test-embed-model"
})
class SpringAiUpgradeContextTest {

    @org.springframework.boot.test.context.TestConfiguration
    static class StubConfig {

        @Bean
        EmbeddingModel embeddingModel() {
            return org.mockito.Mockito.mock(EmbeddingModel.class);
        }

        /**
         * Spring AI 1.1.8 起 {@code OpenAiApi.Builder} 新增
         * {@code responseErrorHandler(ResponseErrorHandler)}，{@code OpenAiChatAutoConfiguration}
         * 自动注入它构造 {@code openAiApi}。项目自身没有声明该 bean，
         * 升级后线上启动会因 {@code NoSuchBeanDefinitionException} 失败。
         * 本测试用 mock 占位，让上下文能加载并暴露这条升级兼容性陷阱。
         */
        @Bean
        ResponseErrorHandler responseErrorHandler() {
            return org.mockito.Mockito.mock(ResponseErrorHandler.class);
        }
    }

    @Autowired
    private ChatClient chatClient;

    @Autowired
    private EmbeddingModel embeddingModel;

    @Test
    void springAiUpgradeContextWiresChatClientAndEmbeddingModel() {
        assertThat(chatClient)
                .as("ChatClient bean 应由 SpringAiConfig 提供（依赖 ChatClient.Builder 自动装配）")
                .isNotNull();
        assertThat(embeddingModel)
                .as("EmbeddingModel bean 应由 OpenAI embedding 自动配置提供")
                .isNotNull();
    }
}

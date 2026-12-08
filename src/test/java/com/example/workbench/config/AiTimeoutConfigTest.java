package com.example.workbench.config;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.util.Properties;
import org.junit.jupiter.api.Test;

/** 防止评测同步调用重新退回 LocalChatClient 硬编码的 20s 超时。 */
class AiTimeoutConfigTest {

    @Test
    void synchronousCallTimeoutIsExplicitAndAlignedWithDefaultChatReadTimeout() throws IOException {
        Properties properties = new Properties();
        try (InputStream input = getClass().getResourceAsStream("/application.properties")) {
            assertThat(input).isNotNull();
            properties.load(input);
        }

        long syncTimeoutMs = defaultMillis(properties, "app.ai.sync-request-timeout-ms");
        long defaultReadTimeoutMs = defaultMillis(properties, "app.ai.default-chat-read-timeout-ms");

        assertThat(syncTimeoutMs).isGreaterThanOrEqualTo(120_000);
        assertThat(syncTimeoutMs).isEqualTo(defaultReadTimeoutMs);
    }

    private static long defaultMillis(Properties properties, String key) {
        String value = properties.getProperty(key);
        assertThat(value).as(key).matches("\\$\\{[A-Z0-9_]+:[0-9]+}");
        return Long.parseLong(value.substring(value.indexOf(':') + 1, value.length() - 1));
    }
}
